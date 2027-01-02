/**
 * Database load over time: average active sessions per bucket, stacked by wait, statement or user.
 *
 * This is the chart competitors open with (Performance Insights, Datadog DBM, pganalyze): one line
 * says how busy the database was, and the slices say why (waiting on IO, a lock, one statement,
 * one user). Data comes from the agent's active-session sampler, which reads the running sessions
 * every 10 seconds; one point is the average over its minute or bucket.
 *
 * Colours follow the XamOps theme: greys for categories, amber only for Lock (sessions blocked by
 * others), which is a state. Greys alone cannot tell many series apart, so the chart names at most
 * three statements or users and folds the rest into "Others"; the table under it lists them all
 * with numbers, and is the accessible reading of the chart.
 */
import { useCallback, useEffect, useMemo, useState } from 'react';
import { Area, AreaChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { Icon } from '@iconify/react';
import type { AgentQueryStat } from '../../../hooks/useDbOpsData';
import {
  fetchActiveSessions, seriesFor, stackRows, WAIT_ORDER,
  type ActiveSessionPoint, type ActiveSessionSeries, type LoadSlice,
} from './workloadApi';

/** Greys stepped for at least 15 OKLab ΔE between neighbours (validated), plus amber for Lock. */
const GREYS = ['#262626', '#5e5e5e', '#949494'];
const REST = '#c4c4c4';
const WAIT_COLOR: Record<string, string> = { CPU: '#262626', IO: '#5e5e5e', Lock: '#b45309', Network: '#949494', Other: '#c4c4c4' };
const NAMED = 3;
const OTHERS = 'Others';

const SLICES: { id: LoadSlice; label: string }[] = [
  { id: 'wait', label: 'Wait' },
  { id: 'query', label: 'Statement' },
  { id: 'user', label: 'User' },
];

const WAIT_HELP: Record<string, string> = {
  CPU: 'Running on CPU, not waiting',
  IO: 'Reading or writing data files',
  Lock: 'Blocked by another session',
  Network: 'Waiting on the client or network',
  Other: 'Other waits (internal, timers, background)',
};

function fmtClock(ts: number, spanHours: number) {
  const d = new Date(ts);
  return spanHours > 24
    ? d.toLocaleDateString([], { month: 'short', day: 'numeric' }) + ' ' + d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
    : d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
}

const fmtAas = (v: number) => (v >= 10 ? v.toFixed(0) : v >= 1 ? v.toFixed(1) : v.toFixed(2));

interface Props {
  accountId: string;
  hours: number;
  /** The database's host as the agent reports it (host:port), and its alias. */
  dbHost?: string;
  dsnAlias?: string;
  /** Statements of this database, to name a statement id in the chart. */
  statements: (AgentQueryStat & { queryId?: string })[];
  /** Opens the statement in the Queries view. */
  onOpenStatement?: (queryId: string) => void;
}

export function LoadChart({ accountId, hours, dbHost, dsnAlias, statements, onOpenStatement }: Props) {
  const [slice, setSlice] = useState<LoadSlice>('wait');
  const [state, setState] = useState<{ status: 'loading' | 'error' | 'ok'; series?: ActiveSessionSeries }>({ status: 'loading' });

  const load = useCallback(async () => {
    setState({ status: 'loading' });
    const res = await fetchActiveSessions(accountId, hours);
    if (!res.ok) { setState({ status: 'error' }); return; }
    setState({ status: 'ok', series: seriesFor(res.data, dbHost, dsnAlias) });
  }, [accountId, hours, dbHost, dsnAlias]);

  useEffect(() => { if (accountId) load(); }, [accountId, load]);

  const statementText = useMemo(() => {
    const m = new Map<string, string>();
    for (const s of statements) if (s.queryId) m.set(s.queryId, s.queryDigest);
    return m;
  }, [statements]);

  const label = useCallback((key: string) => {
    if (slice !== 'query') return key === '(other)' ? OTHERS : key;
    if (key === '(other)') return OTHERS;
    if (key === '(unknown)') return 'Statement id not reported';
    const text = statementText.get(key);
    if (text) return text.replace(/\s+/g, ' ');
    return key.startsWith('text:') ? 'Statement outside the top list' : `Statement ${key} (outside the top list)`;
  }, [slice, statementText]);

  const points: ActiveSessionPoint[] = state.series?.points ?? [];
  const view = useMemo(() => {
    const { rows, series } = stackRows(points, slice);
    let ordered = series;
    if (slice === 'wait') ordered = [...WAIT_ORDER.filter(w => series.includes(w)), ...series.filter(s => !WAIT_ORDER.includes(s))];
    // Name the biggest few in the chart; fold the rest into Others.
    const named = slice === 'wait' ? ordered : ordered.filter(s => s !== '(other)').slice(0, NAMED);
    const folded = ordered.filter(s => !named.includes(s));
    const chartRows = rows.map(r => {
      const out: Record<string, number> = { ts: r.ts };
      for (const s of named) out[s] = r[s] ?? 0;
      if (folded.length) out[OTHERS] = folded.reduce((sum, s) => sum + (r[s] ?? 0), 0);
      return out;
    });
    const chartSeries = folded.length ? [...named, OTHERS] : named;
    // Table: every series with its average and peak over the range.
    const n = Math.max(1, rows.length);
    const table = ordered.map(s => {
      const vals = rows.map(r => r[s] ?? 0);
      return { key: s, avg: vals.reduce((a, b) => a + b, 0) / n, peak: Math.max(0, ...vals) };
    }).sort((a, b) => (a.key === '(other)' ? 1 : 0) - (b.key === '(other)' ? 1 : 0) || b.avg - a.avg);
    const avgTotal = points.reduce((a, p) => a + p.total, 0) / n;
    const peak = points.reduce((best, p) => (p.total > best.total ? p : best), points[0] ?? { total: 0, minute: '' } as ActiveSessionPoint);
    return { chartRows, chartSeries, table, avgTotal, peak };
  }, [points, slice]);

  const colorOf = (s: string, i: number) =>
    slice === 'wait' ? (WAIT_COLOR[s] ?? REST) : s === OTHERS ? REST : GREYS[i] ?? REST;

  return (
    <section className="rounded-xl border border-[rgba(0,0,0,0.08)] bg-white p-4 space-y-3" aria-labelledby="db-load-title">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <h3 id="db-load-title" className="text-sm font-semibold text-[rgba(0,0,0,0.88)]">Database load</h3>
          <p className="text-xs text-[rgba(0,0,0,0.6)] mt-0.5">
            Average sessions running a statement at once, read every 10 seconds.
            {state.series && state.series.bucketMinutes > 1 ? ` Each point averages ${state.series.bucketMinutes} minutes.` : ''}
          </p>
        </div>
        <div className="flex items-center gap-0.5 rounded-lg border border-[rgba(0,0,0,0.1)] p-0.5" role="group" aria-label="Split load by">
          {SLICES.map(s => (
            <button key={s.id} onClick={() => setSlice(s.id)} aria-pressed={slice === s.id}
              className={`h-6 px-2.5 rounded-md text-xs font-medium ${slice === s.id ? 'bg-[rgba(0,0,0,0.85)] text-white' : 'text-[rgba(0,0,0,0.6)] hover:text-[rgba(0,0,0,0.88)]'}`}>
              {s.label}
            </button>
          ))}
        </div>
      </div>

      {state.status === 'loading' && (
        <div className="h-[200px] flex items-center justify-center text-xs text-[rgba(0,0,0,0.55)]" role="status">
          <Icon icon="mdi:loading" width={14} className="animate-spin mr-1.5" />Loading load history…
        </div>
      )}
      {state.status === 'error' && (
        <div className="h-[200px] flex flex-col items-center justify-center gap-2 text-xs text-[rgba(0,0,0,0.6)]" role="alert">
          <span>The load history could not be loaded.</span>
          <button onClick={load} className="px-3 py-1.5 rounded-md border border-[rgba(0,0,0,0.12)] hover:bg-[rgba(0,0,0,0.03)]">Try again</button>
        </div>
      )}
      {state.status === 'ok' && points.length === 0 && (
        <div className="h-[160px] flex flex-col items-center justify-center gap-1 text-center px-6">
          <p className="text-xs font-medium text-[rgba(0,0,0,0.7)]">No load samples for this range yet</p>
          <p className="text-xs text-[rgba(0,0,0,0.55)] max-w-md">
            The agent reads running sessions every 10 seconds from the version that adds this chart. Update the agent
            on this database&apos;s server; the first points show about 5 minutes later.
          </p>
        </div>
      )}
      {state.status === 'ok' && points.length > 0 && (
        <>
          <p className="text-xs text-[rgba(0,0,0,0.7)]">
            <span className="font-semibold text-[rgba(0,0,0,0.88)] tabular-nums">{fmtAas(view.avgTotal)}</span> average
            {view.peak?.minute && <> · peak <span className="font-semibold text-[rgba(0,0,0,0.88)] tabular-nums">{fmtAas(view.peak.total)}</span> at {fmtClock(Date.parse(view.peak.minute), hours)}</>}
          </p>
          <div className="h-[200px]" aria-hidden>
            <ResponsiveContainer width="100%" height="100%">
              <AreaChart data={view.chartRows} margin={{ top: 4, right: 8, left: -20, bottom: 0 }}>
                <CartesianGrid vertical={false} stroke="rgba(0,0,0,0.06)" />
                <XAxis dataKey="ts" type="number" scale="time" domain={['dataMin', 'dataMax']}
                  tickFormatter={(t: number) => fmtClock(t, hours)} tick={{ fontSize: 12, fill: 'rgba(0,0,0,0.55)' }}
                  axisLine={false} tickLine={false} minTickGap={48} />
                <YAxis tick={{ fontSize: 12, fill: 'rgba(0,0,0,0.55)' }} axisLine={false} tickLine={false} width={44}
                  tickFormatter={(v: number) => fmtAas(v)} allowDecimals />
                <Tooltip
                  cursor={{ stroke: 'rgba(0,0,0,0.35)', strokeWidth: 1 }}
                  labelFormatter={(t) => fmtClock(Number(t), 48)}
                  formatter={(v, name) => [fmtAas(Number(v ?? 0)), String(name).length > 60 ? String(name).slice(0, 60) + '…' : String(name)]}
                  contentStyle={{ fontSize: 12, borderRadius: 8, border: '1px solid rgba(0,0,0,0.1)' }}
                />
                {view.chartSeries.map((s, i) => (
                  <Area key={s} type="monotone" dataKey={s} name={s === OTHERS ? OTHERS : label(s)} stackId="load"
                    stroke="#ffffff" strokeWidth={1} fill={colorOf(s, i)} fillOpacity={1} isAnimationActive={false} />
                ))}
              </AreaChart>
            </ResponsiveContainer>
          </div>

          <table className="w-full text-xs">
            <caption className="sr-only">Database load by {slice === 'wait' ? 'wait' : slice === 'query' ? 'statement' : 'user'}, average and peak sessions</caption>
            <thead>
              <tr className="text-left text-[rgba(0,0,0,0.55)]">
                <th scope="col" className="py-1 font-medium">{slice === 'wait' ? 'Wait' : slice === 'query' ? 'Statement' : 'User'}</th>
                <th scope="col" className="py-1 font-medium text-right w-20">Average</th>
                <th scope="col" className="py-1 font-medium text-right w-20">Peak</th>
              </tr>
            </thead>
            <tbody>
              {view.table.slice(0, 11).map(r => {
                const idx = view.chartSeries.indexOf(r.key);
                const swatch = idx >= 0 ? colorOf(r.key, idx) : REST;
                const canOpen = slice === 'query' && onOpenStatement && statementText.has(r.key);
                return (
                  <tr key={r.key} className="border-t border-[rgba(0,0,0,0.05)]">
                    <td className="py-1.5 pr-3 max-w-0">
                      <span className="flex items-center gap-2 min-w-0">
                        <span className="h-2.5 w-2.5 rounded-sm shrink-0" style={{ background: swatch }} aria-hidden />
                        {canOpen ? (
                          <button onClick={() => onOpenStatement!(r.key)} className="truncate text-left font-mono text-[rgba(0,0,0,0.8)] hover:underline underline-offset-2" title={label(r.key)}>
                            {label(r.key)}
                          </button>
                        ) : (
                          <span className={`truncate ${slice === 'query' ? 'font-mono' : ''} text-[rgba(0,0,0,0.8)]`} title={slice === 'wait' ? WAIT_HELP[r.key] : label(r.key)}>
                            {label(r.key)}{slice === 'wait' && WAIT_HELP[r.key] ? <span className="text-[rgba(0,0,0,0.55)]"> · {WAIT_HELP[r.key]}</span> : null}
                          </span>
                        )}
                      </span>
                    </td>
                    <td className="py-1.5 text-right tabular-nums text-[rgba(0,0,0,0.88)]">{fmtAas(r.avg)}</td>
                    <td className="py-1.5 text-right tabular-nums text-[rgba(0,0,0,0.7)]">{fmtAas(r.peak)}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </>
      )}
    </section>
  );
}
