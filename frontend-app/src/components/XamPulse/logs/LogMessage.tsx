import React from 'react';
import type { XpLogRow } from '../../../types/xampulse';
import { parsedRow, redactionParts, shortLogger } from '../../../utils/xampulse/logLine';

/** Text with the agent's redaction tokens shown as "email hidden", "card number hidden" and the like. */
export const LogText: React.FC<{ text: string }> = ({ text }) => (
  <>
    {redactionParts(text).map((p, i) => (typeof p === 'string'
      ? <React.Fragment key={i}>{p}</React.Fragment>
      : <span key={i} className="xp-redacted" title="Hidden by the XamPulse agent before the line left the host">{p.hidden} hidden</span>))}
  </>
);

/**
 * A log line as a list shows it: the logger's class name, the message without the prefix the app wrote before it
 * (time, tenant, thread, level, logger), and a JSON or logfmt line's other keys after its msg. The first line of the
 * message only, unless `whole`.
 */
export const LogMessage: React.FC<{ row: XpLogRow; whole?: boolean }> = ({ row, whole = false }) => {
  const p = parsedRow(row);
  const text = whole ? p.message : p.message.split('\n')[0];
  return (
    <span className="xp-logmsg">
      {p.logger && <><span className="xp-logmsg__lg" title={p.logger}>{shortLogger(p.logger)}</span>{' '}</>}
      <LogText text={text} />
      {p.fields.length > 0 && <>{' '}<span className="xp-logmsg__kv">{p.fields.map(([k, v]) => `${k}=${v}`).join(' ')}</span></>}
    </span>
  );
};
