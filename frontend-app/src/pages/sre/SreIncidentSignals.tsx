import React, { useMemo } from 'react';
import { Link } from 'react-router-dom';
import '../../styles/xampulse.css';
import { ChartSyncProvider } from '../../components/XamPulse/charts/ChartSync';
import { ChartMarker, TimeSeriesChart } from '../../components/XamPulse/charts/TimeSeriesChart';
import { pickSeries } from '../../components/XamPulse/hosts/Resource360Drawer';
import { ErrorState, SkeletonBlock } from '../../components/XamPulse/ui/ui';
import { useHostSummary } from '../../hooks/xampulse/useXamPulseQueries';
import { hostLabel, SreIncident } from './sreApi';
import { incidentWindow, signalLinks } from './sreModel';

const MAX_HOSTS = 3;
const MARKER_KINDS = new Set(['OPENED', 'ACK', 'RESOLVE']);
const percent = (v: number): string => `${v.toFixed(0)}%`;

type Window = ReturnType<typeof incidentWindow>;

const HostSignals: React.FC<{
  accountId: number; instanceId: string; hostNames?: Record<string, string>; win: Window; markers: ChartMarker[]; dark?: boolean;
}> = ({ accountId, instanceId, hostNames, win, markers }) => {
  const { data, isLoading, error } = useHostSummary(accountId, instanceId, win.from, win.to);
  const label = hostLabel(instanceId, hostNames);
  const links = signalLinks(instanceId, accountId, win);
  const heading = label.id ? `CPU and memory on ${label.name} (${label.id})` : `CPU and memory on ${label.name}`;

  let body: React.ReactNode;
  if (error) {
    body = <ErrorState error={error} title="Could not load signals:" compact />;
  } else if (isLoading || !data) {
    body = <SkeletonBlock height={140} label="Loading signals" />;
  } else {
    const series = data.series ?? {};
    const cpu = pickSeries(series, [['system.cpu.utilization', 'Total'], ['system.cpu.utilization{state=steal}', 'Steal'], ['system.cpu.utilization{state=iowait}', 'I/O wait']]);
    const mem = pickSeries(series, [['system.memory.utilization', 'Memory'], ['system.paging.utilization', 'Swap']]);
    const chart = (title: string, s: typeof cpu) => (
      <div className="mt-2">
        <div className="xp-muted xp-t-sm">{title}</div>
        {s.length === 0 ? <p className="xp-muted xp-t-sm">No data for this window.</p> : (
          <TimeSeriesChart
            series={s} height={140} yMax={100} format={percent} showLegend markers={markers}
            ariaLabel={`${title} on ${label.name}`} fromMs={win.fromMs} toMs={win.toMs}
          />
        )}
      </div>
    );
    body = (
      <ChartSyncProvider>
        <div className="grid grid-cols-1 md:grid-cols-2 gap-x-6">
          {chart('CPU', cpu)}
          {chart('Memory', mem)}
        </div>
      </ChartSyncProvider>
    );
  }

  return (
    <div className="mt-3 first:mt-0">
      <div className="xp-t-md font-medium">{heading}</div>
      <div className="mt-0.5 flex gap-3 xp-t-sm">
        <Link to={links.logs} className="xp-link">Logs</Link>
        <Link to={links.host} className="xp-link">Host metrics</Link>
      </div>
      {body}
    </div>
  );
};

/**
 * The incident's hosts' CPU and memory over the incident window, from XamPulse's existing host summary and charts.
 */
export const SreIncidentSignals: React.FC<{ incident: SreIncident; hostNames?: Record<string, string>; dark: boolean }> = ({ incident, hostNames, dark }) => {
  // eslint-disable-next-line react-hooks/exhaustive-deps
  // An open incident's window runs to now: recompute it each minute, as the page polls, so the charts keep up.
  const minute = incident.state === 'RESOLVED' ? 0 : Math.floor(Date.now() / 60_000);
  const win = useMemo(() => incidentWindow(incident, Date.now()), [incident.openedAt, incident.resolvedAt, incident.state, minute]);
  const markers = useMemo<ChartMarker[]>(() => (incident.timeline ?? [])
    .filter((t) => MARKER_KINDS.has(t.kind))
    .map((t) => ({ t: Date.parse(t.ts), label: t.kind }))
    .filter((m) => !Number.isNaN(m.t)), [incident.timeline]);
  const ids = incident.instanceIds ?? [];

  if (ids.length === 0) {
    return <p className="xp-muted xp-t-md">This incident has no host, so there are no host signals.</p>;
  }
  return (
    <div className="xp-root" data-theme={dark ? 'dark' : 'light'} style={{ background: 'transparent', minHeight: 0 }}>
      {ids.slice(0, MAX_HOSTS).map((id) => (
        <HostSignals key={id} accountId={incident.accountId} instanceId={id} hostNames={hostNames} win={win} markers={markers} dark={dark} />
      ))}
      {ids.length > MAX_HOSTS && (
        <p className="mt-3 xp-muted xp-t-sm">and {ids.length - MAX_HOSTS} more {ids.length - MAX_HOSTS === 1 ? 'host' : 'hosts'}</p>
      )}
    </div>
  );
};
