import React, { useState } from 'react';
import type { UseQueryResult } from '@tanstack/react-query';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpContainerProcess, XpContainerProcesses } from '../../../types/xampulse';
import { Card, ErrorState, SkeletonBlock } from '../ui/ui';
import { formatBytes, formatClock, formatDateTime, formatPct, NO_DATA } from '../../../utils/xampulse/format';

const SHOWN = 10;

/**
 * A process's CPU in the container page's unit: percent of one core (as docker stats shows it) when the host's vCPU
 * count is known, else percent of the whole host. Null below the agent's reporting threshold.
 */
export function processCpu(p: XpContainerProcess, hostCpus: number | null | undefined): number | null {
  if (p.cpuPct == null) return null;
  return hostCpus ? p.cpuPct * hostCpus : p.cpuPct;
}

/**
 * "What is running in it?" The processes in the container in the host's newest process scrape at the end of the range,
 * busiest first. CPU is in the page's unit (100% = one core); memory is resident memory, with its share of the host.
 */
export const ContainerProcessesCard: React.FC<{ q: UseQueryResult<XpContainerProcesses, XpApiError> }> = ({ q }) => {
  const [all, setAll] = useState(false);
  const title = 'Processes inside it';
  if (q.isLoading) return <SkeletonBlock height={120} label="Loading its processes" />;
  if (q.error) return <Card title={title} id="xp-cprocs"><ErrorState compact error={q.error} onRetry={() => { void q.refetch(); }} /></Card>;
  const d = q.data;
  if (!d) return null;
  if (!d.reported) {
    return (
      <Card title={title} id="xp-cprocs">
        <p className="xp-muted" style={{ margin: 0, fontSize: 12.5 }}>
          This host sent no process data in the 10 minutes before the end of the range. Process data comes with XamPulse agent 1.2.0 and later.
        </p>
      </Card>
    );
  }
  const perCore = !!d.hostCpus;
  const rows = all ? d.processes : d.processes.slice(0, SHOWN);
  return (
    <Card title={title} id="xp-cprocs" actions={d.at ? <span className="xp-muted" style={{ fontSize: 12 }} title={formatDateTime(d.at)}>as of {formatClock(d.at).slice(0, 5)}</span> : undefined}>
      {d.processes.length === 0 ? (
        <p className="xp-muted" style={{ margin: 0, fontSize: 12.5 }}>
          None of its processes used 0.5% of the host&apos;s CPU or 1% of its memory in the newest scrape (the agent leaves smaller ones out), or the
          host&apos;s agent predates 1.4.3, which tells which container a process runs in.
        </p>
      ) : (
        <>
          <div className="xp-table-wrap">
            <table className="xp-table xp-table--compact">
              <caption className="xp-sr">Processes in the container, busiest first</caption>
              <thead>
                <tr>
                  <th scope="col">Process</th>
                  <th scope="col">User</th>
                  <th scope="col" className="xp-num" title={perCore ? '100% is one full core, as for the container above' : 'Share of the whole host\'s CPU (its vCPU count is not reported)'}>
                    {perCore ? 'CPU' : 'CPU (of host)'}
                  </th>
                  <th scope="col" className="xp-num" title="Resident memory (RSS): libraries shared with other processes count in each">Memory</th>
                  <th scope="col" className="xp-num">Of host RAM</th>
                </tr>
              </thead>
              <tbody>
                {rows.map((p) => {
                  const cpu = processCpu(p, d.hostCpus);
                  return (
                    <tr key={p.pid}>
                      <td><span className="xp-mono">{p.name}</span> <span className="xp-muted">#{p.pid}</span></td>
                      <td>{p.user ?? NO_DATA}</td>
                      <td className="xp-num xp-mono">{cpu == null ? <span className="xp-muted" title="Under 0.5% of the host: not reported">{NO_DATA}</span> : formatPct(cpu, cpu < 10 ? 1 : 0)}</td>
                      <td className="xp-num xp-mono">{p.memBytes != null ? formatBytes(p.memBytes) : <span className="xp-muted" title={p.memPct == null ? 'Under 1% of the host: not reported' : 'The host\'s RAM is not known'}>{NO_DATA}</span>}</td>
                      <td className="xp-num xp-mono">{p.memPct == null ? <span className="xp-muted">{NO_DATA}</span> : formatPct(p.memPct, 1)}</td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
          <p className="xp-muted" style={{ margin: '6px 0 0', fontSize: 12 }}>
            {NO_DATA} is under the agent&apos;s reporting threshold (0.5% of the host&apos;s CPU, 1% of its memory); a process under both is not listed.
            {perCore ? ` CPU: 100% is one of the host's ${d.hostCpus} vCPUs.` : ''}
          </p>
          {d.processes.length > SHOWN && (
            <button type="button" className="xp-btn xp-btn--ghost xp-btn--sm" style={{ marginTop: 6 }} onClick={() => setAll((v) => !v)}>
              {all ? 'Show fewer' : `Show all ${d.processes.length}`}
            </button>
          )}
        </>
      )}
    </Card>
  );
};

export default ContainerProcessesCard;
