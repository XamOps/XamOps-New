/**
 * DBOps Findings UI: the per-database Findings view (list + detail) and the short "top findings"
 * list used on the instance Overview and on the DBOps landing page.
 *
 * Black, white and grey; colour only for impact (red high, amber medium, grey low) and for
 * the fixed state (green), per the XamOps design rules.
 */
import { useState, type ReactNode } from 'react';
import { Icon } from '@iconify/react';
import type { Fix, FixImpact } from './dbOpsFixes';
import { FIX_THRESHOLDS } from './dbOpsFixes';
import { SNOOZE_DAYS, shownStatus, type FixStatusMap, type ShownStatus, type StoredStatus } from './fixStatus';

const IMPACT_LABEL: Record<FixImpact, string> = { high: 'High', medium: 'Medium', low: 'Low' };
const IMPACT_TEXT: Record<FixImpact, string> = { high: 'text-red-700', medium: 'text-amber-700', low: 'text-[rgba(0,0,0,0.55)]' };
const IMPACT_DOT: Record<FixImpact, string> = { high: 'bg-red-600', medium: 'bg-amber-500', low: 'bg-[rgba(0,0,0,0.3)]' };
const STATUS_LABEL: Record<ShownStatus, string> = { open: 'Open', done: 'Done', snoozed: 'Snoozed' };

export function ImpactLabel({ impact }: { impact: FixImpact }) {
  return (
    <span className={`inline-flex items-center gap-1.5 text-[12px] font-semibold whitespace-nowrap ${IMPACT_TEXT[impact]}`}>
      <span className={`w-2 h-2 rounded-[2px] ${IMPACT_DOT[impact]}`} />
      {IMPACT_LABEL[impact]}
    </span>
  );
}

function fmtWhen(iso?: string) {
  if (!iso) return '';
  const t = Date.parse(iso);
  if (Number.isNaN(t)) return '';
  const mins = Math.round((Date.now() - t) / 60_000);
  if (mins < 1) return 'just now';
  if (mins < 60) return `${mins} min ago`;
  if (mins < 48 * 60) return `${Math.round(mins / 60)} h ago`;
  return new Date(t).toLocaleDateString();
}

// ── Verdict + short list (Overview and landing page) ───────────────────────────

export type VerdictTone = 'red' | 'amber' | 'green' | 'grey';

/**
 * "Needs attention" / "Watch" / "Healthy" from the open fixes. Pass `checked: false` for a
 * database with no data to judge, and `loading: true` while its data is still arriving, so
 * neither reads as an all-clear.
 */
export function fixVerdict(
  open: Fix[],
  state: { checked?: boolean; loading?: boolean } = {},
): { word: string; tone: VerdictTone; detail: string } {
  if (state.loading) return { word: 'Checking', tone: 'grey', detail: 'reading the latest data' };
  if (state.checked === false && open.length === 0) {
    return { word: 'No data', tone: 'grey', detail: 'no agent data or checks for this database yet' };
  }
  const high = open.filter(f => f.impact === 'high').length;
  if (high > 0) return { word: 'Needs attention', tone: 'red', detail: `${high} high-impact finding${high > 1 ? 's' : ''} open` };
  if (open.some(f => f.impact === 'medium')) return { word: 'Watch', tone: 'amber', detail: `${open.length} finding${open.length > 1 ? 's' : ''} open, none high impact` };
  if (open.length > 0) return { word: 'Healthy', tone: 'green', detail: `${open.length} low-impact finding${open.length > 1 ? 's' : ''} open` };
  return { word: 'Healthy', tone: 'green', detail: 'no open findings' };
}

const TONE: Record<VerdictTone, { text: string; dot: string }> = {
  red: { text: 'text-red-700', dot: 'bg-red-600' },
  amber: { text: 'text-amber-700', dot: 'bg-amber-500' },
  green: { text: 'text-[#0b8f5a]', dot: 'bg-[#0b8f5a]' },
  grey: { text: 'text-[rgba(0,0,0,0.6)]', dot: 'bg-[rgba(0,0,0,0.3)]' },
};

export function VerdictLine({ open }: { open: Fix[] }) {
  const v = fixVerdict(open);
  return (
    <span className={`inline-flex items-center gap-2 text-[13px] font-semibold ${TONE[v.tone].text}`}>
      <span className={`w-2 h-2 rounded-[2px] ${TONE[v.tone].dot}`} />
      {v.word}: <span className="font-medium">{v.detail}</span>
    </span>
  );
}

export function TopFixes({
  title, fixes, limit, onOpen, onAll, emptyText, showInstance, note, headerRight,
}: {
  title: string;
  fixes: Fix[];
  limit: number;
  onOpen: (fix: Fix) => void;
  onAll?: () => void;
  emptyText: string;
  showInstance?: boolean;
  note?: string;
  headerRight?: ReactNode;
}) {
  const shown = fixes.slice(0, limit);
  return (
    <section className="bg-white border border-[rgba(0,0,0,0.08)] rounded-xl" aria-label={title}>
      <div className="px-5 py-3.5 border-b border-[rgba(0,0,0,0.06)] flex flex-wrap items-baseline justify-between gap-2">
        <div className="flex flex-wrap items-baseline gap-3">
          <h3 className="text-[13px] font-semibold text-[rgba(0,0,0,0.88)]">{title}</h3>
          {headerRight}
        </div>
        <div className="flex items-baseline gap-3">
          {note && <span className="text-xs text-[rgba(0,0,0,0.55)]">{note}</span>}
          {onAll && fixes.length > 0 && (
            <button onClick={onAll} className="text-[12px] font-semibold text-[rgba(0,0,0,0.88)] hover:underline underline-offset-2">
              All {fixes.length} finding{fixes.length > 1 ? 's' : ''}
            </button>
          )}
        </div>
      </div>
      {shown.length === 0 ? (
        <p className="px-5 py-4 text-[13px] text-[rgba(0,0,0,0.55)]">{emptyText}</p>
      ) : (
        <ul>
          {shown.map(f => (
            <li key={f.id} className="border-b border-[rgba(0,0,0,0.05)] last:border-b-0">
              <button onClick={() => onOpen(f)}
                className="w-full text-left px-5 py-3 grid grid-cols-[76px_minmax(0,1fr)_auto] gap-4 items-center hover:bg-[rgba(0,0,0,0.02)] transition-colors">
                <ImpactLabel impact={f.impact} />
                <span className="min-w-0 flex flex-col gap-0.5">
                  <span className="text-[13px] font-semibold text-[rgba(0,0,0,0.88)] truncate">{f.title}</span>
                  <span className="text-[12px] text-[rgba(0,0,0,0.55)] truncate">
                    {showInstance ? `${f.instanceId} · ${f.type} · ` : ''}{f.reason}
                  </span>
                </span>
                <span title={f.gain} className="text-[12px] text-[rgba(0,0,0,0.55)] max-w-[260px] truncate hidden md:block">{f.gain}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

// ── Fixes tab ──────────────────────────────────────────────────────────────────

type Filter = 'open' | 'closed' | 'all';

export function FixesTab({
  fixes, statuses, onSetStatus, selectedId, onSelect, sourcesNote, saveError,
}: {
  fixes: Fix[];
  statuses: FixStatusMap;
  /** A mark that could not be saved on the server. */
  saveError?: string | null;
  onSetStatus: (fixId: string, status: StoredStatus | null) => void;
  selectedId: string | null;
  onSelect: (id: string | null) => void;
  /** Which data the list was built from, for the caption and the empty state. */
  sourcesNote: string;
}) {
  const [filter, setFilter] = useState<Filter>('open');
  const withStatus = fixes.map(f => ({ fix: f, ...shownStatus(f, statuses) }));
  const open = withStatus.filter(x => x.status === 'open');
  const closed = withStatus.filter(x => x.status !== 'open');
  const selected = selectedId ? withStatus.find(x => x.fix.id === selectedId) : undefined;
  if (selected) {
    return <FixDetail fix={selected.fix} status={selected.status} stillDetected={selected.stillDetected} at={selected.at} until={selected.until}
      by={statuses[selected.fix.id]?.by} saveError={saveError}
      onBack={() => onSelect(null)} onSetStatus={s => onSetStatus(selected.fix.id, s)} />;
  }
  const rows = filter === 'open' ? open : filter === 'closed' ? closed : withStatus;
  const kpis = [
    { label: 'Open findings', value: open.length, sub: open.length ? [...new Set(open.map(x => x.fix.type))].join(', ') : 'Nothing to do right now', tone: '' },
    { label: 'High impact', value: open.filter(x => x.fix.impact === 'high').length, sub: 'Act on these first', tone: open.some(x => x.fix.impact === 'high') ? 'text-red-700' : '' },
    { label: 'Done', value: closed.filter(x => x.status === 'done').length, sub: 'Re-checked on the next collection', tone: '' },
    { label: 'Snoozed', value: closed.filter(x => x.status === 'snoozed').length, sub: `Back in the open list after ${SNOOZE_DAYS} days`, tone: '' },
  ];
  return (
    <div className="space-y-4">
      <div className="bg-white border border-[rgba(0,0,0,0.08)] rounded-xl grid grid-cols-2 lg:grid-cols-4 divide-x divide-[rgba(0,0,0,0.06)]">
        {kpis.map(k => (
          <div key={k.label} className="px-5 py-4">
            <p className="text-xs font-semibold uppercase tracking-wider text-[rgba(0,0,0,0.55)]">{k.label}</p>
            <p className={`text-[24px] leading-8 font-bold tabular-nums ${k.tone || 'text-[rgba(0,0,0,0.88)]'}`}>{k.value}</p>
            <p className="text-xs text-[rgba(0,0,0,0.55)] truncate">{k.sub}</p>
          </div>
        ))}
      </div>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div role="group" aria-label="Status" className="inline-flex gap-0.5 p-0.5 rounded-lg border border-[rgba(0,0,0,0.08)] bg-[rgba(0,0,0,0.02)]">
          {([['open', `Open (${open.length})`], ['closed', `Snoozed or done (${closed.length})`], ['all', 'All']] as [Filter, string][]).map(([k, l]) => (
            <button key={k} aria-pressed={filter === k} onClick={() => setFilter(k)}
              className={`px-3 py-1.5 rounded-md text-[12px] font-semibold transition-colors ${filter === k ? 'bg-white text-[rgba(0,0,0,0.88)] shadow-[0_0_0_1px_rgba(0,0,0,0.08)]' : 'text-[rgba(0,0,0,0.55)] hover:text-[rgba(0,0,0,0.75)]'}`}>
              {l}
            </button>
          ))}
        </div>
        <p className="text-xs text-[rgba(0,0,0,0.55)]">{sourcesNote}</p>
      </div>
      <div className="bg-white border border-[rgba(0,0,0,0.08)] rounded-xl overflow-x-auto">
        {rows.length === 0 ? (
          <p className="px-5 py-6 text-[13px] text-[rgba(0,0,0,0.55)]">
            {filter === 'open'
              ? 'No open findings. Nothing in the latest data crosses a threshold worth acting on.'
              : 'Nothing here for this filter.'}
          </p>
        ) : (
          <table className="w-full text-[13px] min-w-[760px]">
            <thead>
              <tr className="text-left text-xs font-semibold uppercase tracking-wider text-[rgba(0,0,0,0.55)] bg-[rgba(0,0,0,0.02)] border-b border-[rgba(0,0,0,0.06)]">
                <th scope="col" className="px-4 py-2.5 w-[11%]">Impact</th>
                <th scope="col" className="px-4 py-2.5 w-[12%]">Type</th>
                <th scope="col" className="px-4 py-2.5">Finding</th>
                <th scope="col" className="px-4 py-2.5 w-[24%]">Expected gain</th>
                <th scope="col" className="px-4 py-2.5 w-[12%]">Status</th>
              </tr>
            </thead>
            <tbody>
              {rows.map(({ fix, status, stillDetected }) => (
                <tr key={fix.id} className="border-b border-[rgba(0,0,0,0.05)] last:border-b-0 hover:bg-[rgba(0,0,0,0.02)] cursor-pointer" onClick={() => onSelect(fix.id)}>
                  <td className="px-4 py-3 align-top"><ImpactLabel impact={fix.impact} /></td>
                  <td className="px-4 py-3 align-top text-[rgba(0,0,0,0.55)]">{fix.type}</td>
                  <td className="px-4 py-3 align-top">
                    <button className="text-left font-semibold text-[rgba(0,0,0,0.88)] hover:underline underline-offset-2" onClick={e => { e.stopPropagation(); onSelect(fix.id); }}>
                      {fix.title}
                    </button>
                    <p className="text-[12px] text-[rgba(0,0,0,0.55)] mt-0.5">{fix.reason}</p>
                  </td>
                  <td className="px-4 py-3 align-top text-[12px] text-[rgba(0,0,0,0.6)]">{fix.gain}</td>
                  <td className={`px-4 py-3 align-top text-[12px] font-semibold ${status === 'done' ? 'text-[#0b8f5a]' : status === 'snoozed' ? 'text-[rgba(0,0,0,0.55)]' : stillDetected ? 'text-amber-700' : 'text-[rgba(0,0,0,0.88)]'}`}>
                    {stillDetected ? 'Still detected' : STATUS_LABEL[status]}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
    </div>
  );
}

function FixDetail({ fix, status, stillDetected, at, until, by, saveError, onBack, onSetStatus }: {
  fix: Fix; status: ShownStatus; stillDetected: boolean; at?: string; until?: string; by?: string; saveError?: string | null;
  onBack: () => void; onSetStatus: (s: StoredStatus | null) => void;
}) {
  const [confirm, setConfirm] = useState<StoredStatus | null>(null);
  const [copied, setCopied] = useState(false);
  const copy = () => {
    if (!fix.command) return;
    navigator.clipboard?.writeText(fix.command).then(() => { setCopied(true); setTimeout(() => setCopied(false), 2000); }).catch(() => {});
  };
  return (
    <div className="space-y-4">
      <div className="flex flex-col gap-1.5">
        <button onClick={onBack} className="self-start text-[12px] font-medium text-[rgba(0,0,0,0.55)] hover:text-[rgba(0,0,0,0.88)] inline-flex items-center gap-1">
          <Icon icon="mdi:arrow-left" width={13} /> All findings
        </button>
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div className="min-w-0 max-w-[760px] space-y-1.5">
            <h3 className="text-[18px] font-semibold leading-snug text-[rgba(0,0,0,0.88)]">{fix.title}</h3>
            <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-[12px] text-[rgba(0,0,0,0.55)]">
              <ImpactLabel impact={fix.impact} />
              <span>{fix.type}</span>
              <span>From {fix.source}{fix.collectedAt ? `, collected ${fmtWhen(fix.collectedAt)}` : ''}</span>
              <span className={`font-semibold ${status === 'done' ? 'text-[#0b8f5a]' : stillDetected ? 'text-amber-700' : 'text-[rgba(0,0,0,0.88)]'}`}>
                {stillDetected ? 'Still detected' : STATUS_LABEL[status]}{status === 'snoozed' && until ? ` until ${new Date(until).toLocaleDateString()}` : at && status !== 'open' ? ` ${fmtWhen(at)}` : ''}{by && status !== 'open' ? ` by ${by}` : ''}
              </span>
            </div>
          </div>
          {status === 'open' ? (
            <div className="flex gap-2">
              <button onClick={() => setConfirm('snoozed')} className="h-9 px-3 rounded-md border border-[rgba(0,0,0,0.15)] bg-white text-[13px] font-semibold text-[rgba(0,0,0,0.88)] hover:bg-[rgba(0,0,0,0.03)]">Snooze {SNOOZE_DAYS} days</button>
              <button onClick={() => setConfirm('done')} className="h-9 px-3 rounded-md border border-[rgba(0,0,0,0.88)] bg-[rgba(0,0,0,0.88)] text-[13px] font-semibold text-white hover:bg-[rgba(0,0,0,0.75)]">Mark done</button>
            </div>
          ) : (
            <button onClick={() => onSetStatus(null)} className="h-9 px-3 rounded-md border border-[rgba(0,0,0,0.15)] bg-white text-[13px] font-semibold text-[rgba(0,0,0,0.88)] hover:bg-[rgba(0,0,0,0.03)]">Reopen</button>
          )}
        </div>
      </div>
      {confirm && (
        <div role="alertdialog" aria-label={confirm === 'done' ? 'Mark done' : 'Snooze'} className="border border-[rgba(0,0,0,0.12)] rounded-xl bg-white px-5 py-4 flex flex-wrap items-center justify-between gap-3">
          <p className="text-[13px] text-[rgba(0,0,0,0.7)] max-w-[640px]">
            {confirm === 'done'
              ? 'XamOps checks this again once the agent sends newer data, and reopens it as "still detected" if the problem is still there. Nothing runs on your database from here.'
              : `It leaves the open list for ${SNOOZE_DAYS} days and stops counting toward this database's state, then comes back if it is still detected. You can reopen it sooner. Everyone on this account sees it as snoozed.`}
          </p>
          <div className="flex gap-2">
            <button onClick={() => setConfirm(null)} className="h-8 px-3 rounded-md border border-[rgba(0,0,0,0.15)] bg-white text-[12px] font-semibold">Cancel</button>
            <button onClick={() => { onSetStatus(confirm); setConfirm(null); }} className="h-8 px-3 rounded-md bg-[rgba(0,0,0,0.88)] text-white text-[12px] font-semibold">
              {confirm === 'done' ? 'Mark done' : `Snooze ${SNOOZE_DAYS} days`}
            </button>
          </div>
        </div>
      )}
      {saveError && (
        <p role="alert" className="text-[12px] text-red-700 bg-red-50 border border-red-200 rounded-lg px-4 py-2.5">{saveError}</p>
      )}
      {stillDetected && (
        <p className="text-[12px] text-amber-800 bg-amber-50 border border-amber-200 rounded-lg px-4 py-2.5">
          {by ? `${by} marked` : 'This was marked'} this done {fmtWhen(at)}, but data collected since then still shows the problem.
        </p>
      )}
      <div className="grid gap-4 lg:grid-cols-[minmax(0,3fr)_minmax(0,2fr)] items-start">
        <div className="space-y-4 min-w-0">
          <section className="bg-white border border-[rgba(0,0,0,0.08)] rounded-xl px-5 py-4 space-y-3">
            <h4 className="text-[13px] font-semibold text-[rgba(0,0,0,0.88)]">Why</h4>
            <p className="text-[13px] leading-relaxed text-[rgba(0,0,0,0.75)]">{fix.why}</p>
            <table className="w-full text-[13px] border border-[rgba(0,0,0,0.06)] rounded-lg overflow-hidden">
              <thead>
                <tr className="text-left text-xs font-semibold uppercase tracking-wider text-[rgba(0,0,0,0.55)] bg-[rgba(0,0,0,0.02)]">
                  <th scope="col" className="px-3 py-2 w-[40%]">Evidence</th>
                  <th scope="col" className="px-3 py-2">Value</th>
                </tr>
              </thead>
              <tbody>
                {fix.evidence.map(e => (
                  <tr key={e.label} className="border-t border-[rgba(0,0,0,0.05)]">
                    <td className="px-3 py-2 text-[rgba(0,0,0,0.55)] align-top">{e.label}</td>
                    <td className="px-3 py-2 font-medium text-[rgba(0,0,0,0.85)] break-words tabular-nums">{e.value}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </section>
          {(fix.command || fix.notes.length > 0) && (
          <section className="bg-white border border-[rgba(0,0,0,0.08)] rounded-xl px-5 py-4 space-y-3">
            <div className="flex items-center justify-between gap-3">
              <h4 className="text-[13px] font-semibold text-[rgba(0,0,0,0.88)]">{fix.command ? (fix.candidate ? 'Candidate fix: check the plan, then run' : 'Run this') : 'What to do'}</h4>
              {fix.command && (
                <button onClick={copy} className="h-8 px-3 rounded-md border border-[rgba(0,0,0,0.15)] bg-white text-[12px] font-semibold inline-flex items-center gap-1.5 hover:bg-[rgba(0,0,0,0.03)]">
                  <Icon icon={copied ? 'mdi:check' : 'mdi:content-copy'} width={13} />
                  {copied ? 'Copied' : fix.commandKind === 'shell' ? 'Copy command' : 'Copy SQL'}
                </button>
              )}
            </div>
            {fix.command && (
              <pre className="bg-[#171717] text-[#F5F5F5] rounded-lg px-4 py-3 text-[12px] leading-relaxed font-mono whitespace-pre-wrap break-words">{fix.command}</pre>
            )}
            <ul className="space-y-1.5">
              {fix.notes.map(n => (
                <li key={n} className="flex gap-2 text-[13px] leading-relaxed text-[rgba(0,0,0,0.65)]">
                  <span className="mt-[7px] w-1.5 h-1.5 rounded-[2px] bg-[rgba(0,0,0,0.3)] shrink-0" />
                  <span>{n}</span>
                </li>
              ))}
            </ul>
          </section>
          )}
        </div>
        <div className="space-y-4 min-w-0">
          <section className="bg-white border border-[rgba(0,0,0,0.08)] rounded-xl px-5 py-4 space-y-2">
            <h4 className="text-[13px] font-semibold text-[rgba(0,0,0,0.88)]">What changes</h4>
            <p className="text-[13px] leading-relaxed text-[rgba(0,0,0,0.75)]">{fix.gain}</p>
          </section>
          <section className="bg-white border border-[rgba(0,0,0,0.08)] rounded-xl px-5 py-4 space-y-2">
            <h4 className="text-[13px] font-semibold text-[rgba(0,0,0,0.88)]">Risk</h4>
            <p className="text-[13px] leading-relaxed text-[rgba(0,0,0,0.75)]">{fix.risk}</p>
          </section>
          <p className="text-xs leading-relaxed text-[rgba(0,0,0,0.55)] px-1">
            Nothing runs on your database from XamOps{fix.command ? ': copy the command and run it in your own client' : ''}. Thresholds: vacuum once dead rows pass the autovacuum trigger (50 + 20% of live rows), slow statements from {FIX_THRESHOLDS.slowAvgSeconds * 1000} ms average, cache hit below {FIX_THRESHOLDS.cacheHitWarn * 100}%.
          </p>
        </div>
      </div>
    </div>
  );
}
