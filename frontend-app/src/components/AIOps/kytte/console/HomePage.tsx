import React, { useMemo, useState } from 'react';
import { Icon } from '@iconify/react';
import { Link, useNavigate } from 'react-router-dom';
import { agentOf, groupByAgent, inWindow, isCompleted, issueSummary, parseTs } from '../kytteMetrics';
import { useKytteData } from './data';
import { BASE, C, PageHeader, Pill } from './ui';

const SHORTCUTS: { label: string; icon: string; to: string }[] = [
  { label: 'Uncover', icon: 'lucide:scan-search', to: `${BASE}/issues` },
  { label: 'Cover', icon: 'lucide:shield-check', to: `${BASE}/detectors` },
  { label: 'Act', icon: 'lucide:zap', to: `${BASE}/remediation` },
];

const WorthCard: React.FC<{ q: string; badge?: React.ReactNode; value: React.ReactNode; sub: React.ReactNode; body?: React.ReactNode; link: { to: string; label: string } }> = ({ q, badge, value, sub, body, link }) => (
  <div className="p-4 flex flex-col min-h-[188px]">
    <div className="flex items-start justify-between gap-2">
      <p className={`text-[10px] font-semibold uppercase tracking-wider ${C.muted}`}>{q}</p>
      {badge}
    </div>
    <p className={`mt-2 font-mono text-[22px] font-semibold ${C.strong}`}>{value}</p>
    <p className={`text-[11px] ${C.muted}`}>{sub}</p>
    {body && <div className={`mt-3 text-[12px] ${C.text}`}>{body}</div>}
    <Link to={link.to} className={`mt-auto pt-3 inline-flex items-center gap-1 text-[12px] font-medium ${C.brand} hover:underline`}>
      {link.label} <Icon icon="lucide:arrow-right" width={12} />
    </Link>
  </div>
);

/**
 * Home: Kytte's front page. The ask box searches the runs (the AI answer stays in Kytte), and the
 * "Worth knowing" cards sum up the last 7 days from the shared traces and issues.
 */
const HomePage: React.FC = () => {
  const { traces, issues } = useKytteData();
  const navigate = useNavigate();
  const [ask, setAsk] = useState('');
  const week = useMemo(() => inWindow(traces, '7d'), [traces]);
  const sum = issueSummary(issues);
  const failingAgents = useMemo(() => groupByAgent(week).filter(a => a.failed > 0).sort((a, b) => b.failed - a.failed), [week]);
  const weekAgo = Date.now() - 7 * 864e5;
  const fresh = issues.filter(i => (parseTs(i.first_seen) ?? 0) >= weekAgo).sort((a, b) => (b.flagged ?? 0) - (a.flagged ?? 0));
  const needsYou = issues.filter(i => i.fix === 'needs-you').sort((a, b) => (b.flagged ?? 0) - (a.flagged ?? 0));
  const failedRuns = week.filter(t => !isCompleted(t)).length;

  const submit = (e: React.FormEvent) => {
    e.preventDefault();
    navigate(`${BASE}/executions${ask.trim() ? `?q=${encodeURIComponent(ask.trim())}` : ''}`);
  };

  return (
    <div className="min-h-full flex flex-col">
      <PageHeader crumbs={[]} title="Agent Observability" subtitle="Xammer's AI agents: runs, issues and fixes from Kytte" />
      <div className="flex-1 flex flex-col items-center justify-center px-6 py-20 bg-[radial-gradient(circle,#ECEAE5_1px,transparent_1px)] [background-size:18px_18px]">
        <p className={`flex items-center gap-1.5 text-[11px] font-semibold uppercase tracking-[0.18em] ${C.brand}`}>
          <span className={`w-3.5 h-3.5 rounded-full ${C.brandBg}`} /> Ask XamOps
        </p>
        <h1 className={`mt-2 text-[24px] font-semibold ${C.strong} text-center`}>
          How can XamOps improve your <span className={C.brand}>reliability</span> today?
        </h1>
        <form onSubmit={submit} className={`mt-5 w-full max-w-[596px] rounded-xl border ${C.border} bg-[#FAF9F6] shadow-sm`}>
          <input value={ask} onChange={e => setAsk(e.target.value)} placeholder="Search your agents' runs" aria-label="Search your agents' runs"
            className={`w-full bg-transparent px-3.5 pt-3.5 pb-2 text-[14px] ${C.text} placeholder:text-[#8A857C] focus:outline-none`} />
          <div className="flex items-center justify-between px-3 pb-2.5">
            <span className={`text-[11px] ${C.muted}`}>Searches questions, agents and run ids</span>
            <button type="submit" aria-label="Search runs" className="w-7 h-7 rounded-full bg-[#E7E5E0] flex items-center justify-center hover:bg-[#DAD7D0]">
              <Icon icon="lucide:arrow-up" width={14} />
            </button>
          </div>
        </form>
        <div className="mt-3 flex gap-2">
          {SHORTCUTS.map(s => (
            <Link key={s.label} to={s.to} className={`inline-flex items-center gap-1.5 px-2.5 py-1 rounded-md border ${C.border} bg-white text-[12px] font-medium ${C.text} hover:bg-[#F7F6F2]`}>
              <Icon icon={s.icon} width={13} className={C.muted} />{s.label}
            </Link>
          ))}
        </div>
      </div>

      <section className={`border-t ${C.border} bg-white/60 px-6 py-6`}>
        <div className="max-w-[788px] mx-auto">
          <div className="flex items-center justify-between mb-3">
            <p className={`text-[14px] font-semibold ${C.strong}`}>
              Worth knowing <span className={`ml-2 text-[12px] font-normal ${C.muted}`}>
                {sum.needsYou ? `${sum.needsYou} thing${sum.needsYou === 1 ? '' : 's'} need${sum.needsYou === 1 ? 's' : ''} your decision.` : 'Nothing needs your decision.'}
              </span>
            </p>
            <span className={`font-mono text-[11px] uppercase tracking-widest ${C.muted}`}>Last 7 days</span>
          </div>
          <div className={`grid grid-cols-2 lg:grid-cols-4 rounded-lg border ${C.border} ${C.paper} divide-x ${C.divide}`}>
            <WorthCard q="What got fixed?" value={sum.solved} sub={`solved, of ${sum.total} issues tracked`}
              body={<span className={C.muted}>{sum.ready} ready · {sum.needsYou} your call · {sum.learning} learning</span>}
              link={{ to: `${BASE}/remediation`, label: 'Remediation' }} />
            <WorthCard q="What needs me?" badge={sum.needsYou ? <Pill>Waiting</Pill> : undefined} value={sum.needsYou} sub="fixes wait on you"
              body={needsYou[0] ? <>Top: {needsYou[0].title}</> : 'Nothing waits on you.'}
              link={{ to: needsYou[0] ? `${BASE}/issues/${encodeURIComponent(needsYou[0].id)}` : `${BASE}/issues`, label: 'Review' }} />
            <WorthCard q="Who fails most?" badge={failingAgents.length ? <Pill tone="red">Failing</Pill> : <Pill tone="green">Healthy</Pill>}
              value={failingAgents[0]?.agent ?? 'None'} sub={`${failedRuns} failed run${failedRuns === 1 ? '' : 's'}, 7 days`}
              body={failingAgents[0] ? `${failingAgents[0].failed} of ${failingAgents[0].executions} runs failed.` : 'No agent had a failed run this week.'}
              link={{ to: `${BASE}/workflows`, label: 'See agents' }} />
            <WorthCard q="What's new?" badge={fresh.length ? <Pill>New</Pill> : undefined} value={fresh.length} sub="new failure patterns, 7 days"
              body={fresh[0] ? <>Loudest: {fresh[0].title}{fresh[0].flagged ? ` (${fresh[0].flagged} times)` : ''}.</> : `${new Set(week.map(agentOf)).size} agents ran this week.`}
              link={{ to: `${BASE}/issues`, label: 'See issues' }} />
          </div>
        </div>
      </section>
    </div>
  );
};

export default HomePage;
