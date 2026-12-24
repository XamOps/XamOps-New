import React, { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { xampulseApi, isXpDemo } from '../../../api/xampulseApi';
import type { XpLogRow } from '../../../types/xampulse';
import { Drawer, ErrorState, SeverityBadge, SkeletonBlock } from '../ui/ui';
import { formatClock, formatDateTime } from '../../../utils/xampulse/format';
import { loggedTenant, parsedRow, type LogRepeat } from '../../../utils/xampulse/logLine';
import { xamPulseTracePath } from '../../../constants/xampulseTabs';
import { LogMessage } from './LogMessage';

interface Props {
  row: XpLogRow;
  onClose: () => void;
  /** Adds a filter, e.g. instance:i-123, to the explorer query. */
  onFilter: (field: string, value: string) => void;
  onShowPattern: (row: XpLogRow) => void;
  permalink: string;
  /** The host's name, when the host list has one. */
  hostName?: string;
  /** Set when the row picked stood for repeats folded into it. */
  repeat?: LogRepeat;
}

/** Copies text, saying so on the button for a moment. */
function useCopied(): [string | null, (key: string, text: string) => void] {
  const [copied, setCopied] = useState<string | null>(null);
  const timer = useRef<number | undefined>(undefined);
  useEffect(() => () => window.clearTimeout(timer.current), []);
  const copy = (key: string, text: string) => {
    void navigator.clipboard.writeText(text)
      .then(() => {
        setCopied(key);
        window.clearTimeout(timer.current);
        timer.current = window.setTimeout(() => setCopied(null), 1500);
      })
      .catch(() => setCopied(null));
  };
  return [copied, copy];
}

export const LogDetailDrawer: React.FC<Props> = ({ row, onClose, onFilter, onShowPattern, permalink, hostName, repeat }) => {
  const [copied, copy] = useCopied();
  const ctxQ = useQuery({ queryKey: ['xp', isXpDemo() ? 'demo' : 'live', 'logctx', row.accountId, row.id], queryFn: () => xampulseApi.logContext(row.accountId, row.id, 20, 20), retry: false });
  const p = parsedRow(row);
  const tenant = loggedTenant(p.tenant);
  const opt = (k: string, v: string | null | undefined): [string, string][] => (v ? [[k, v]] : []);
  const fields: [string, string][] = [
    ['Time', formatDateTime(row.ts)],
    ...(repeat ? ([['Repeats', `${repeat.count} lines like this, ${formatClock(repeat.oldestTs)} to ${formatClock(repeat.newestTs)}`]] as [string, string][]) : []),
    ['Host', hostName ? `${hostName} (${row.instanceId})` : row.instanceId], ['Service', row.service],
    ...opt('Logger', p.logger), ...opt('Thread', p.thread), ...(p.tenant ? ([['Tenant', tenant ?? 'none']] as [string, string][]) : []),
    ...p.fields,
    ['Source', row.source], ['Region', row.region],
    ...(row.containerId ? ([['Container', row.container ? `${row.container} (${row.containerId.slice(0, 12)})` : row.containerId]] as [string, string][]) : []), ...opt('Trace id', row.traceId),
    ['Row ID', row.id], ['Account', String(row.accountId)],
    ...Object.keys(row.attrs).filter((k) => k !== 'xp.demo').map((k): [string, string] => [`attr.${k}`, row.attrs[k]]),
  ];
  return (
    <Drawer title={<div className="xp-row"><SeverityBadge severity={row.severity} /><strong>Log line</strong></div>} onClose={onClose} label="Log line details">
      <div>
        <pre className="xp-code" aria-label="Raw log line" style={{ maxHeight: 220, whiteSpace: 'pre-wrap', wordBreak: 'normal', overflowWrap: 'anywhere', margin: 0 }}>
          {p.prefix ? <><span className="xp-muted">{p.prefix}</span>{row.body.slice(p.prefix.length)}</> : row.body}
        </pre>
        {p.prefix && <p className="xp-hint" style={{ margin: '6px 0 0' }}>The grey part is what the app wrote before its message. Its time, level, logger and thread are in the fields below; the list leaves it out.</p>}
        {(p.format === 'json' || p.format === 'logfmt') && <p className="xp-hint" style={{ margin: '6px 0 0' }}>A {p.format === 'json' ? 'JSON' : 'logfmt'} line: the list shows its msg first, then its other keys.</p>}
      </div>
      <div className="xp-row">
        <button type="button" className="xp-btn" onClick={() => onShowPattern(row)}>Show only this pattern</button>
        <button type="button" className="xp-btn" onClick={() => onFilter('instance_id', row.instanceId)}>Only this host</button>
        {row.containerId && <button type="button" className="xp-btn" onClick={() => onFilter('container', row.container ?? row.containerId!.slice(0, 12))}>Only this container</button>}
        {row.traceId && /^[0-9a-f]{32}$/.test(row.traceId) && (
          <Link className="xp-btn" to={xamPulseTracePath(row.traceId, row.accountId, row.ts)} title="The request this line was written in, across every service it touched">Open the trace</Link>
        )}
        <button type="button" className="xp-btn" onClick={() => copy('line', row.body)}>{copied === 'line' ? 'Line copied' : 'Copy line'}</button>
        <button type="button" className="xp-btn" onClick={() => copy('link', permalink)}>{copied === 'link' ? 'Link copied' : 'Copy link'}</button>
      </div>
      <dl style={{ display: 'grid', gridTemplateColumns: 'max-content 1fr', gap: '6px 16px', margin: 0 }}>
        {fields.map(([k, v], i) => (<React.Fragment key={`${k}-${i}`}><dt className="xp-muted">{k}</dt><dd className="xp-mono" style={{ margin: 0, overflowWrap: 'anywhere' }}>{v}</dd></React.Fragment>))}
      </dl>
      <section aria-label="Surrounding lines">
        <h3 style={{ margin: '0 0 8px' }}>Around this line</h3>
        {ctxQ.isLoading && <SkeletonBlock height={140} />}
        {ctxQ.error && <ErrorState error={ctxQ.error} compact onRetry={() => { void ctxQ.refetch(); }} />}
        {ctxQ.data && (
          <div className="xp-code" style={{ maxHeight: 320, wordBreak: 'normal', overflowWrap: 'anywhere' }}>
            {[...ctxQ.data.before, ctxQ.data.anchor, ...ctxQ.data.after].map((r) => (
              <div key={r.id} style={{ background: r.id === row.id ? 'color-mix(in srgb, var(--xp-accent) 22%, transparent)' : undefined, fontWeight: r.id === row.id ? 700 : 400 }}>
                <span className="xp-muted">{formatClock(r.ts, true)}</span> <span className={`xp-sev--${r.severity}`}>{r.severity}</span> <LogMessage row={r} />
              </div>
            ))}
          </div>
        )}
      </section>
    </Drawer>
  );
};
