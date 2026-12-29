import React, { useEffect, useMemo, useState } from 'react';
import { Icon } from '@iconify/react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { fetchDetectorCatalogue, useKytteUpstream, type KytteJudge, type KytteRule } from '../../../../hooks/useKytte';
import { catalogueRows, detectorsFromIssues, inWindow, isFlagged, type CatalogueRow } from '../kytteMetrics';
import { useKytteData } from './data';
import {
  BASE, C, CardTitle, Dot, EmptyState, Field, FilterBar, FilterSelect, KpiRow, Loading, PageHeader, Panel, Pill, SearchField, SubTabs, TableHead, Th, rowClass,
} from './ui';

type Catalogue = { judges: KytteJudge[]; rules: KytteRule[] };

/** The judge and rule catalogue, loaded once per visit; null while loading, 'error' when Kytte did not answer. */
const useCatalogue = () => {
  const [cat, setCat] = useState<Catalogue | null | 'error'>(null);
  useEffect(() => {
    let live = true;
    fetchDetectorCatalogue().then(c => { if (live) setCat(c); }).catch(() => { if (live) setCat('error'); });
    return () => { live = false; };
  }, []);
  return cat;
};

const titleCase = (s: string) => s.replace(/_/g, ' ').replace(/\b\w/g, c => c.toUpperCase());
const statusOf = (r: CatalogueRow) => (r.suspended ? 'paused' : r.active ? 'live' : 'retired');

const StatusPill: React.FC<{ row: CatalogueRow }> = ({ row }) => {
  const s = statusOf(row);
  if (s === 'live') return <Pill dot><span className="text-[#047857]">Live</span></Pill>;
  if (s === 'paused') return <Pill tone="amber" title={row.suspendedReason ?? undefined}>Paused</Pill>;
  return <Pill>Retired</Pill>;
};

const executorLabel = (r: CatalogueRow) => (r.kind === 'judge' ? (r.executor === 'Unbound judge' ? 'Unbound' : r.executor) : 'XamOps Brain');

export const DetectorsPage: React.FC = () => {
  const { issues, traces } = useKytteData();
  const navigate = useNavigate();
  const cat = useCatalogue();
  const coverage = useKytteUpstream<{ checked_pct?: number; steps_checked?: number; steps_total?: number }>('/v2/evaluations/coverage', { window_hours: 168, limit: 4 });
  const [q, setQ] = useState('');
  const [category, setCategory] = useState('any');
  const [type, setType] = useState('any');
  const [status, setStatus] = useState('any');

  const rows: CatalogueRow[] = useMemo(() => {
    if (cat && cat !== 'error') return catalogueRows(cat.judges, cat.rules, issues);
    // Without the catalogue, the detectors attached to issues are all there is.
    return detectorsFromIssues(issues).map((d): CatalogueRow => ({
      key: `${d.kind === 'judge' ? 'judge' : 'rule'}:${d.id}`, name: d.name, kind: (d.kind === 'judge' ? 'judge' : 'rule') as CatalogueRow['kind'], category: d.category ?? 'rule', severity: null,
      catches: d.catches ?? '', description: null, executor: d.executor ?? 'Kytte logic', findings: d.flagged ?? 0, checked: d.judged ?? null,
      active: d.active, suspended: false, suspendedReason: null, runsOn: null, thresholds: [], questions: [], why: null, fix: null, issueId: d.issueId,
    }));
  }, [cat, issues]);

  const categories = [...new Set(rows.map(r => r.category))].sort();
  const ql = q.toLowerCase();
  const visible = rows.filter(r => (!ql || `${r.name} ${r.category} ${r.catches}`.toLowerCase().includes(ql))
    && (category === 'any' || r.category === category) && (type === 'any' || r.kind === type) && (status === 'any' || statusOf(r) === status));
  const live = rows.filter(r => statusOf(r) === 'live').length;
  const week = inWindow(traces, '7d');
  const findings = rows.reduce((a, r) => a + r.findings, 0);

  if (cat === null && rows.length === 0) return <Loading />;

  return (
    <>
      <PageHeader crumbs={[{ label: 'Detectors', icon: 'lucide:scale' }]} title="Detectors"
        subtitle="Catch agent failures before your users do. Judge detectors score each step as it runs; XamOps detectors sweep for the same issues across executions." />
      <div className="p-6 space-y-4">
        <KpiRow items={[
          { label: 'Coverage', value: (coverage.data?.checked_pct ?? 0).toFixed(1), unit: '%', hint: coverage.data?.steps_total != null ? `${coverage.data.steps_checked ?? 0} of ${coverage.data.steps_total} eligible steps checked` : 'eligible steps checked' },
          { label: 'Detectors live', value: live, unit: `of ${rows.length}`, hint: 'judges and XamOps Brain' },
          { label: 'Total', value: findings, hint: `${week.filter(isFlagged).length} flagged over 7 days` },
        ]} />
        <Panel className="overflow-hidden">
          <FilterBar count={`${visible.length} detectors`}>
            <SearchField value={q} onChange={setQ} placeholder="Search by name or category..." />
            <FilterSelect label="Category" value={category} onChange={setCategory} width="w-[136px]" options={[{ key: 'any', label: 'All categories' }, ...categories.map(c => ({ key: c, label: titleCase(c) }))]} />
            <FilterSelect label="Type" value={type} onChange={setType} width="w-[110px]" options={[{ key: 'any', label: 'All' }, { key: 'judge', label: 'Judge detector' }, { key: 'rule', label: 'XamOps detector' }]} />
            <FilterSelect label="Status" value={status} onChange={setStatus} width="w-[100px]" options={[{ key: 'any', label: 'All' }, { key: 'live', label: 'Live' }, { key: 'paused', label: 'Paused' }, { key: 'retired', label: 'Retired' }]} />
          </FilterBar>
          {cat === 'error' && <p className="px-4 pb-2 text-[12px] text-[#B45309]">The full catalogue did not load; showing the detectors attached to issues.</p>}
          {visible.length === 0 ? <EmptyState title="No detectors match" /> : (
            <table className="w-full text-[13px]">
              <TableHead><Th>Name</Th><Th>Type</Th><Th>Catches</Th><Th>Executor</Th><Th right>Findings · 30d</Th><Th right>Agreement</Th><Th>Status</Th><Th /></TableHead>
              <tbody>
                {visible.map(r => (
                  <tr key={r.key} className={rowClass} onClick={() => navigate(`${BASE}/detectors/${encodeURIComponent(r.key)}`)}>
                    <td className="px-3 py-2.5">
                      <div className="flex items-start gap-2"><span className="mt-1.5"><Dot tone={statusOf(r) === 'live' ? 'blue' : 'gray'} /></span>
                        <div><p className={`font-medium ${C.strong}`}>{r.name}</p><p className={`text-[11px] ${C.muted}`}>Built-in · {titleCase(r.category)}</p></div>
                      </div>
                    </td>
                    <td className={`px-3 py-2.5 whitespace-nowrap ${C.text}`}><Icon icon={r.kind === 'judge' ? 'lucide:scale' : 'lucide:brain'} width={13} className={`inline mr-1 ${C.muted}`} />{r.kind === 'judge' ? 'Judge detector' : 'XamOps detector'}</td>
                    <td className={`px-3 py-2.5 max-w-[380px] truncate ${C.text}`} title={r.catches}>{r.catches}</td>
                    <td className={`px-3 py-2.5 whitespace-nowrap ${C.text}`}><Icon icon={r.kind === 'judge' ? 'lucide:box' : 'lucide:brain'} width={13} className={`inline mr-1 ${C.muted}`} />{executorLabel(r)}</td>
                    <td className={`px-3 py-2.5 text-right font-mono ${C.brand}`}>{r.findings}</td>
                    <td className={`px-3 py-2.5 text-right ${C.muted}`}>–</td>
                    <td className="px-3 py-2.5"><StatusPill row={r} /></td>
                    <td className="px-3 py-2.5 text-right"><Icon icon="lucide:chevron-right" width={15} className={C.muted} /></td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </Panel>
      </div>
    </>
  );
};

/** One detector: what it catches, the rule or rubric behind it, and how it runs. */
export const DetectorDetail: React.FC = () => {
  const { key = '' } = useParams();
  const { issues } = useKytteData();
  const cat = useCatalogue();
  const [tab, setTab] = useState('definition');
  const [kind, id] = [key.slice(0, key.indexOf(':')), key.slice(key.indexOf(':') + 1)];

  if (cat === null) return <Loading />;
  const judge = cat !== 'error' && kind === 'judge' ? cat.judges.find(j => j.id === id) : undefined;
  const rule = cat !== 'error' && kind === 'rule' ? cat.rules.find(r => r.detector_type === id) : undefined;
  const row = cat !== 'error' ? catalogueRows(judge ? [judge] : [], rule ? [rule] : [], issues)[0] : undefined;
  if (!row) return <EmptyState title="Detector not found" body="It may have been removed from Kytte's catalogue." />;

  return (
    <>
      <PageHeader crumbs={[{ label: 'Detectors', to: `${BASE}/detectors` }, { label: row.catches || row.name }]}
        above={<span className="uppercase tracking-wider font-semibold">{row.kind === 'judge' ? 'Judge detector' : 'XamOps detector'}</span>}
        title={row.name} subtitle={<span className="flex flex-wrap items-center gap-1.5"><span className="font-mono">{id}</span><Pill>Built-in</Pill><StatusPill row={row} />{row.severity && <Pill>{titleCase(row.severity)} severity</Pill>}</span>} />
      <div className="p-6 space-y-4">
        <SubTabs value={tab} onChange={setTab} tabs={[{ key: 'definition', label: 'Definition' }, { key: 'findings', label: 'Findings' }]} />
        <KpiRow items={[
          { label: 'Flagged · 30d', value: row.findings },
          { label: row.kind === 'judge' ? 'Verdicts written' : 'Candidates, last scan', value: row.checked ?? '-' },
        ]} />
        {tab === 'definition' ? (
          <div className="grid grid-cols-1 lg:grid-cols-[minmax(0,1fr)_330px] gap-4 items-start">
            <div className="space-y-4">
              <Panel className="overflow-hidden">
                <CardTitle title="What this detector catches" right={<span className={`text-[11px] ${C.muted}`}>Built-in</span>} />
                <div className="p-4 space-y-3 text-[13px]">
                  <div><p className={`text-[11px] ${C.muted} mb-1`}>Name</p><p className={`px-2.5 py-1.5 rounded-md border ${C.border} bg-white`}>{row.catches || row.name}</p></div>
                  {row.description && <div><p className={`text-[11px] ${C.muted} mb-1`}>Description</p><p className={`px-2.5 py-1.5 rounded-md border ${C.border} bg-white`}>{row.description}</p></div>}
                </div>
              </Panel>
              <Panel className="overflow-hidden">
                <CardTitle title="Definition" />
                <div className="p-4 text-[12px] space-y-3">
                  {row.why && <p className={`font-mono p-3 rounded-md border ${C.border} bg-white whitespace-pre-wrap`}>{row.why}</p>}
                  {row.thresholds.length > 0 && (
                    <div><p className={`text-[11px] ${C.muted} mb-1`}>Thresholds</p>
                      <ul className={`rounded-md border ${C.border} bg-white divide-y ${C.divide}`}>
                        {row.thresholds.map(t => <li key={t.label} className="flex justify-between px-3 py-1.5"><span>{t.label}</span><span className="font-mono">{t.value}</span></li>)}
                      </ul>
                    </div>
                  )}
                  {row.questions.length > 0 && (
                    <div><p className={`text-[11px] ${C.muted} mb-1`}>Decision questions</p>
                      <ol className="list-decimal pl-5 space-y-1">{row.questions.map(qq => <li key={qq}>{qq}</li>)}</ol>
                    </div>
                  )}
                  {row.fix && <div><p className={`text-[11px] ${C.muted} mb-1`}>Suggested fix</p><p>{row.fix}</p></div>}
                  {!row.why && row.thresholds.length === 0 && row.questions.length === 0 && <p className={C.muted}>Kytte gives no rule text for this detector.</p>}
                </div>
              </Panel>
            </div>
            <Panel className="overflow-hidden">
              <CardTitle title="How it runs" right={<span className={`text-[11px] ${C.muted}`}>Built-in</span>} />
              <dl className={`px-4 py-2 divide-y ${C.divide}`}>
                {rule && <Field label="Reads">{rule.runs_on ?? '-'}</Field>}
                {rule && <Field label="Decides">{rule.decides_label ?? '-'}</Field>}
                {rule && <Field label="Raises">{rule.raises_label ?? '-'}</Field>}
                <Field label="Engine">{executorLabel(row)}</Field>
                <Field label="Family">{titleCase(rule?.family ?? judge?.family ?? row.category)}</Field>
                <Field label="Category">{titleCase(row.category)}</Field>
                {row.severity && <Field label="Severity">{titleCase(row.severity)}</Field>}
                <Field label="Rollout"><StatusPill row={row} /></Field>
              </dl>
            </Panel>
          </div>
        ) : (
          <Panel className="overflow-hidden">
            <CardTitle title="Findings" sub={`${row.findings} in the last 30 days`} />
            {row.issueId ? (
              <Link to={`${BASE}/issues/${encodeURIComponent(row.issueId)}`} className="flex items-center justify-between px-4 py-3 text-[13px] hover:bg-[#F7F6F2]">
                <span>{issues.find(i => i.id === row.issueId)?.title ?? 'Open the issue'}</span><Icon icon="lucide:chevron-right" width={14} className={C.muted} />
              </Link>
            ) : <EmptyState title="No findings yet" body="Steps this detector flags appear here." />}
          </Panel>
        )}
      </div>
    </>
  );
};
