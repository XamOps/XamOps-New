import React, { useMemo, useState } from 'react';
import { Icon } from '@iconify/react';
import { useKytte, fetchTraceSpans, type KytteTrace } from '../../hooks/useKytte';

const fmtDuration = (ns: number | null) => {
  if (ns == null) return '-';
  const s = ns / 1e9;
  return s >= 1 ? `${s.toFixed(1)}s` : `${Math.round(s * 1000)}ms`;
};
const fmtCost = (v: number | null | undefined) => (v == null ? '-' : `$${v.toFixed(4)}`);
const fmtTime = (iso: string | null) => (iso ? new Date(iso + (iso.endsWith('Z') ? '' : 'Z')).toLocaleString() : '-');
const traceCost = (t: KytteTrace) => t.agg_total_cost ?? t.total_cost ?? null;
const traceTokens = (t: KytteTrace) => t.agg_total_tokens ?? t.total_tokens ?? null;
const isError = (t: KytteTrace) => t.status !== 'success' || (t.agg_error_count ?? 0) > 0;

const Kpi: React.FC<{ label: string; value: string }> = ({ label, value }) => (
  <div className="bg-white border border-[rgba(0,0,0,0.12)] rounded-xl p-4">
    <p className="text-[11px] uppercase tracking-wide text-[rgba(0,0,0,0.5)]">{label}</p>
    <p className="mt-1 text-xl font-semibold text-[rgba(0,0,0,0.88)] tabular-nums">{value}</p>
  </div>
);

const Notice: React.FC<{ icon: string; title: string; body: string; onRetry?: () => void }> = ({ icon, title, body, onRetry }) => (
  <div className="bg-white border border-[rgba(0,0,0,0.12)] rounded-xl text-center py-16 px-8">
    <Icon icon={icon} width={28} className="mx-auto mb-3 text-[rgba(0,0,0,0.4)]" />
    <h2 className="text-[15px] font-semibold text-[rgba(0,0,0,0.88)]">{title}</h2>
    <p className="mt-1 text-sm text-[rgba(0,0,0,0.5)] max-w-xl mx-auto">{body}</p>
    {onRetry && (
      <button onClick={onRetry} className="mt-4 px-3 py-1.5 text-xs font-medium border border-[rgba(0,0,0,0.12)] rounded-md hover:bg-[rgba(0,0,0,0.03)]">
        Retry
      </button>
    )}
  </div>
);

const AgentObservabilityTab: React.FC = () => {
  const { state, traces, totalTraces, issues, reload } = useKytte(50);
  const [openId, setOpenId] = useState<string | null>(null);
  const [spans, setSpans] = useState<Record<string, any[] | 'error' | 'loading'>>({});

  const stats = useMemo(() => {
    const n = traces.length || 1;
    const errors = traces.filter(isError).length;
    const durations = traces.map(t => t.duration_ns ?? 0);
    return {
      errorRate: (errors / n) * 100,
      avgDuration: durations.reduce((a, b) => a + b, 0) / n,
      cost: traces.reduce((a, t) => a + (traceCost(t) ?? 0), 0),
      tokens: traces.reduce((a, t) => a + (traceTokens(t) ?? 0), 0),
    };
  }, [traces]);

  const toggle = async (id: string) => {
    if (openId === id) return setOpenId(null);
    setOpenId(id);
    if (spans[id]) return;
    setSpans(s => ({ ...s, [id]: 'loading' }));
    try {
      const items = await fetchTraceSpans(id);
      setSpans(s => ({ ...s, [id]: items }));
    } catch {
      setSpans(s => ({ ...s, [id]: 'error' }));
    }
  };

  if (state === 'loading') return <div className="py-16 text-center text-sm text-[rgba(0,0,0,0.5)]">Loading agent traces...</div>;
  if (state === 'restricted')
    return <Notice icon="mdi:lock-outline" title="Restricted" body="Agent observability shows Xammer's own agent traffic and is limited to Xammer administrators." />;
  if (state === 'not_configured')
    return <Notice icon="mdi:key-alert-outline" title="Kytte is not configured" body="Set KYTTE_API_KEY on xamops-service to enable this tab." />;
  if (state === 'error')
    return <Notice icon="mdi:alert-circle-outline" title="Could not load Kytte data" body="The Kytte API did not respond as expected." onRetry={reload} />;

  return (
    <div className="space-y-6">
      <div className="grid grid-cols-2 lg:grid-cols-5 gap-4">
        <Kpi label="Total traces" value={totalTraces.toLocaleString()} />
        <Kpi label={`Error rate (last ${traces.length})`} value={`${stats.errorRate.toFixed(1)}%`} />
        <Kpi label="Avg duration" value={fmtDuration(stats.avgDuration)} />
        <Kpi label="Cost (shown)" value={fmtCost(stats.cost)} />
        <Kpi label="Tokens (shown)" value={stats.tokens.toLocaleString()} />
      </div>

      <section className="bg-white border border-[rgba(0,0,0,0.12)] rounded-xl">
        <header className="px-4 py-3 border-b border-[rgba(0,0,0,0.08)] flex items-center justify-between">
          <h3 className="text-sm font-semibold text-[rgba(0,0,0,0.88)]">Issues ({issues.length})</h3>
          <button onClick={reload} className="text-xs text-[rgba(0,0,0,0.6)] hover:text-black inline-flex items-center gap-1">
            <Icon icon="mdi:refresh" width={14} /> Refresh
          </button>
        </header>
        {issues.length === 0 ? (
          <p className="p-4 text-sm text-[rgba(0,0,0,0.5)]">No issues detected.</p>
        ) : (
          <ul className="divide-y divide-[rgba(0,0,0,0.06)]">
            {issues.map(i => (
              <li key={i.id} className="px-4 py-3 flex items-start gap-3">
                <Icon icon={i.solved ? 'mdi:check-circle-outline' : 'mdi:alert-outline'} width={16} className={i.solved ? 'text-emerald-600 mt-0.5' : 'text-amber-600 mt-0.5'} />
                <div className="min-w-0 flex-1">
                  <p className="text-sm font-medium text-[rgba(0,0,0,0.88)]">{i.title}</p>
                  <p className="text-xs text-[rgba(0,0,0,0.5)]">
                    {[i.subtitle, i.category, i.detector].filter(Boolean).join(' · ')}
                  </p>
                </div>
                <div className="text-right text-[11px] text-[rgba(0,0,0,0.5)] shrink-0">
                  {i.flagged != null && <p>{i.flagged} flagged</p>}
                  <p>last seen {fmtTime(i.last_seen)}</p>
                </div>
              </li>
            ))}
          </ul>
        )}
      </section>

      <section className="bg-white border border-[rgba(0,0,0,0.12)] rounded-xl overflow-x-auto">
        <header className="px-4 py-3 border-b border-[rgba(0,0,0,0.08)]">
          <h3 className="text-sm font-semibold text-[rgba(0,0,0,0.88)]">Recent traces</h3>
        </header>
        <table className="w-full text-xs">
          <thead>
            <tr className="text-left text-[rgba(0,0,0,0.5)] border-b border-[rgba(0,0,0,0.08)]">
              <th className="px-4 py-2 font-medium">Agent / question</th>
              <th className="px-4 py-2 font-medium">Status</th>
              <th className="px-4 py-2 font-medium">Started</th>
              <th className="px-4 py-2 font-medium text-right">Duration</th>
              <th className="px-4 py-2 font-medium text-right">Tokens</th>
              <th className="px-4 py-2 font-medium text-right">Cost</th>
              <th className="px-4 py-2 font-medium">Model</th>
            </tr>
          </thead>
          <tbody>
            {traces.map(t => (
              <React.Fragment key={t.id}>
                <tr onClick={() => void toggle(t.id)} className="border-b border-[rgba(0,0,0,0.05)] hover:bg-[rgba(0,0,0,0.02)] cursor-pointer">
                  <td className="px-4 py-2 max-w-[360px]">
                    <p className="font-medium text-[rgba(0,0,0,0.88)] truncate">{t.metadata?.agent_name ?? t.name}</p>
                    {t.user_question && <p className="text-[rgba(0,0,0,0.5)] truncate">{t.user_question}</p>}
                  </td>
                  <td className="px-4 py-2">
                    <span className={`px-2 py-0.5 rounded-full text-[11px] ${isError(t) ? 'bg-red-100 text-red-700' : 'bg-emerald-100 text-emerald-700'}`}>
                      {isError(t) ? 'error' : t.status}
                    </span>
                  </td>
                  <td className="px-4 py-2 whitespace-nowrap">{fmtTime(t.start_time)}</td>
                  <td className="px-4 py-2 text-right tabular-nums">{fmtDuration(t.duration_ns)}</td>
                  <td className="px-4 py-2 text-right tabular-nums">{(traceTokens(t) ?? 0).toLocaleString()}</td>
                  <td className="px-4 py-2 text-right tabular-nums">{fmtCost(traceCost(t))}</td>
                  <td className="px-4 py-2 truncate max-w-[200px]">{(t.agg_models ?? []).join(', ') || '-'}</td>
                </tr>
                {openId === t.id && (
                  <tr className="bg-[rgba(0,0,0,0.02)]">
                    <td colSpan={7} className="px-4 py-3">
                      {spans[t.id] === 'loading' && <p className="text-[rgba(0,0,0,0.5)]">Loading steps...</p>}
                      {spans[t.id] === 'error' && <p className="text-red-600">Could not load steps.</p>}
                      {Array.isArray(spans[t.id]) && (
                        <ol className="space-y-1">
                          {(spans[t.id] as any[]).map((s, idx) => (
                            <li key={s.id ?? idx} className="flex items-center gap-3">
                              <span className="w-16 text-[rgba(0,0,0,0.4)]">{s.type}</span>
                              <span className="flex-1 truncate text-[rgba(0,0,0,0.88)]">{s.name}</span>
                              <span className={s.status === 'success' ? 'text-emerald-700' : 'text-red-700'}>{s.status}</span>
                              <span className="w-16 text-right tabular-nums">{fmtDuration(s.duration_ns)}</span>
                            </li>
                          ))}
                        </ol>
                      )}
                    </td>
                  </tr>
                )}
              </React.Fragment>
            ))}
          </tbody>
        </table>
      </section>
    </div>
  );
};

export default AgentObservabilityTab;
