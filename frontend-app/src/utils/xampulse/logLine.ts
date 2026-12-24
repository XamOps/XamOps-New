import type { XpLogRow } from '../../types/xampulse';
import { formatClock, formatCount, formatDateTime } from './format';

/** How a line was written: an app's own prefix then its message, JSON, logfmt, or plain text. */
export type LogFormat = 'app' | 'json' | 'logfmt' | 'plain';

export interface ParsedLogLine {
  /**
   * What the app wrote before its message (time, tenant, thread, level, logger): the row already shows the time and
   * level, so the row leaves it out and the raw line shows it greyed. Empty for JSON, logfmt and plain lines.
   */
  prefix: string;
  logger?: string;
  thread?: string;
  tenant?: string;
  /** The message: after the prefix, or the msg field of a JSON or logfmt line. May hold more lines (a stack trace). */
  message: string;
  /** A JSON or logfmt line's other keys, in the order written. */
  fields: [string, string][];
  format: LogFormat;
}

const LEVEL = '(?:TRACE|DEBUG|INFO|WARN|WARNING|ERROR|FATAL)';
const TS = '\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:[.,]\\d{1,9})?(?:Z|[+-]\\d{2}:?\\d{2})?';
const LOGGER = '[A-Za-z_$][\\w$.-]*';
// Logback as XamOps writes it: `2026-12-24 13:17:58.304 [NO-TENANT] [main] INFO  o.a.k.c.NetworkClient - message`,
// with or without the bracketed tenant and thread.
const APP = new RegExp(`^(${TS})\\s+((?:\\[[^\\]\\n]*\\]\\s+){0,3})(${LEVEL})\\s+(${LOGGER})\\s+-\\s`);
// Spring Boot's default: `2026-12-24T13:17:58.304+05:30  INFO 1 --- [app] [  main] o.s.b.Starter   : message`.
const BOOT = new RegExp(`^(${TS})\\s+(${LEVEL})\\s+\\d+\\s+---\\s+((?:\\[[^\\]\\n]*\\]\\s*)+)(${LOGGER})\\s+:\\s`);
const bracketed = (s: string): string[] => Array.from(s.matchAll(/\[([^\]\n]*)\]/g), (m) => m[1].trim());

const SKIP_KEYS = new Set(['level', 'lvl', 'severity', 'time', 'ts', 'timestamp', '@timestamp', 'msg', 'message']);
const asText = (v: unknown): string => (typeof v === 'string' ? v : JSON.stringify(v));

function parseJson(body: string): ParsedLogLine | null {
  const t = body.trim();
  if (!t.startsWith('{') || !t.endsWith('}')) return null;
  let o: unknown;
  try { o = JSON.parse(t); } catch { return null; }
  if (!o || typeof o !== 'object' || Array.isArray(o)) return null;
  const rec = o as Record<string, unknown>;
  const message = typeof rec.msg === 'string' ? rec.msg : typeof rec.message === 'string' ? rec.message : null;
  if (message === null) return null;
  const logger = rec.logger ?? rec.logger_name;
  const thread = rec.thread ?? rec.thread_name;
  const fields = Object.entries(rec)
    .filter(([k, v]) => !SKIP_KEYS.has(k) && !['logger', 'logger_name', 'thread', 'thread_name'].includes(k) && v !== null && v !== undefined)
    .map(([k, v]): [string, string] => [k, asText(v)]);
  return { prefix: '', logger: typeof logger === 'string' ? logger : undefined, thread: typeof thread === 'string' ? thread : undefined, message, fields, format: 'json' };
}

const PAIR = /([\w.@/-]+)=("(?:[^"\\]|\\.)*"|[^\s"]*)/g;
const unquote = (v: string): string => {
  if (!v.startsWith('"')) return v;
  try { return JSON.parse(v) as string; } catch { return v.slice(1, -1); }
};

/** key=value pairs covering the whole line, one of them msg; nested once when msg is itself logfmt (pmm-client). */
function parseLogfmt(line: string, depth = 0): ParsedLogLine | null {
  if (line.includes('\n') || !/(^|\s)msg=/.test(line)) return null;
  const pairs: [string, string][] = [];
  let covered = 0;
  for (const m of line.matchAll(PAIR)) { pairs.push([m[1], unquote(m[2])]); covered += m[0].length; }
  if (pairs.length < 2 || covered < line.replace(/\s+/g, '').length * 0.9) return null;
  const msg = pairs.find(([k]) => k === 'msg')?.[1] ?? '';
  const rest = pairs.filter(([k]) => !SKIP_KEYS.has(k));
  const inner = depth === 0 ? parseLogfmt(msg, 1) : null;
  if (inner) return { ...inner, fields: [...inner.fields, ...rest.filter(([k]) => !inner.fields.some(([ik]) => ik === k))] };
  return { prefix: '', message: msg, fields: rest, format: 'logfmt' };
}

/** Splits a log line into what the app wrote around its message and the message itself. Pure; never throws. */
export function parseLogBody(body: string): ParsedLogLine {
  const app = APP.exec(body);
  if (app) {
    const b = bracketed(app[2]);
    return {
      prefix: app[0], logger: app[4], thread: b.length ? b[b.length - 1] : undefined, tenant: b.length >= 2 ? b[0] : undefined,
      message: body.slice(app[0].length), fields: [], format: 'app',
    };
  }
  const boot = BOOT.exec(body);
  if (boot) {
    const b = bracketed(boot[3]);
    return { prefix: boot[0], logger: boot[4], thread: b.length ? b[b.length - 1] : undefined, message: body.slice(boot[0].length), fields: [], format: 'app' };
  }
  return parseJson(body) ?? parseLogfmt(body.trim()) ?? { prefix: '', message: body, fields: [], format: 'plain' };
}

const parsedCache = new WeakMap<XpLogRow, ParsedLogLine>();
/** parseLogBody for a row, once per row object: a list re-renders its rows on every scroll. */
export function parsedRow(row: XpLogRow): ParsedLogLine {
  let p = parsedCache.get(row);
  if (!p) { p = parseLogBody(row.body); parsedCache.set(row, p); }
  return p;
}

/** A logger's class name: `org.apache.kafka.clients.NetworkClient` → `NetworkClient`. */
export const shortLogger = (logger: string): string => logger.slice(logger.lastIndexOf('.') + 1) || logger;

/** The tenant an app logged, or null when it logged none (XamOps writes NO-TENANT). */
export const loggedTenant = (tenant: string | undefined): string | null => (!tenant || /^no-?tenant$/i.test(tenant) || tenant === '-' ? null : tenant);

/** What the agent hid, by its replacement token: [REDACTED_EMAIL], [REDACTED_CARD], …, and [REDACTED] for secrets. */
const HIDDEN: Record<string, string> = { EMAIL: 'email', CARD: 'card number', AWS_KEY: 'AWS key', JWT: 'token', '': 'secret' };
export type LogTextPart = string | { hidden: string };
/** Text with the agent's redaction tokens as parts of their own, so they can read "email hidden" in place. */
export function redactionParts(text: string): LogTextPart[] {
  const out: LogTextPart[] = [];
  let last = 0;
  for (const m of text.matchAll(/\[REDACTED(?:_([A-Z_]+))?\]/g)) {
    const at = m.index ?? 0;
    if (at > last) out.push(text.slice(last, at));
    out.push({ hidden: HIDDEN[m[1] ?? ''] ?? (m[1] ?? '').toLowerCase().replace(/_/g, ' ') });
    last = at + m[0].length;
  }
  if (last < text.length) out.push(text.slice(last));
  return out;
}

/** A line's message with its variable parts (numbers, hex ids) blanked, so repeats of one kind of line compare equal. */
export function logTemplate(row: XpLogRow): string {
  return parsedRow(row).message.split('\n')[0].replace(/\b[0-9a-f]{8,}\b/gi, '#').replace(/\d+/g, '#').trim();
}

export interface LogRepeat { count: number; oldestTs: string; newestTs: string }
export interface LogListItem { row: XpLogRow; repeat?: LogRepeat }

/** Repeats fold into the first (newest) line of their kind while each comes within this long of the one before. */
export const FOLD_GAP_MS = 60_000;

/**
 * Folds repeats: a line from the same source (account, host, service, container) at the same level with the same
 * template as a line above it joins that line's row, while it is within FOLD_GAP_MS of the oldest line folded in so
 * far. A reconnect loop of 40 lines over a minute becomes one row with ×40 and its first and last time; the lines in
 * between keep their order. Rows come newest first, as every log list shows them.
 */
export function foldLogRows(rows: XpLogRow[]): LogListItem[] {
  const groups: { row: XpLogRow; count: number; oldest: number; newest: number; oldestTs: string; newestTs: string }[] = [];
  const open = new Map<string, number>();
  for (const r of rows) {
    const t = Date.parse(r.ts);
    const key = [r.accountId, r.instanceId, r.service, r.containerId ?? '', r.severity, logTemplate(r)].join('\u0000');
    const gi = open.get(key);
    if (gi !== undefined) {
      const g = groups[gi];
      if (Math.abs(g.oldest - t) <= FOLD_GAP_MS || Math.abs(g.newest - t) <= FOLD_GAP_MS) {
        g.count += 1;
        if (t < g.oldest) { g.oldest = t; g.oldestTs = r.ts; }
        if (t > g.newest) { g.newest = t; g.newestTs = r.ts; }
        continue;
      }
    }
    open.set(key, groups.length);
    groups.push({ row: r, count: 1, oldest: t, newest: t, oldestTs: r.ts, newestTs: r.ts });
  }
  return groups.map((g) => (g.count > 1 ? { row: g.row, repeat: { count: g.count, oldestTs: g.oldestTs, newestTs: g.newestTs } } : { row: g.row }));
}

/** "12:44:03" or, when the two times fall on different days, "Dec 23 23:58:10". */
function spanClock(a: number, b: number): [string, string] {
  const sameDay = new Date(a).toDateString() === new Date(b).toDateString();
  return sameDay ? [formatClock(a), formatClock(b)] : [formatDateTime(a), formatDateTime(b)];
}

/**
 * The line above a log list, in plain words: how many lines, from when to when, whether repeats are folded, and
 * whether older lines are still to load. "The newest 495 lines, 12:44:03 to 13:17:58, newest first · repeats folded
 * into 300 rows · scroll for older lines".
 */
export function logListSummary(o: { rows: XpLogRow[]; shownRows: number; more: boolean; loadingMore: boolean }): string {
  const n = o.rows.length;
  if (n === 0) return 'No lines';
  const times = o.rows.map((r) => Date.parse(r.ts)).filter(Number.isFinite);
  const [from, to] = spanClock(Math.min(...times), Math.max(...times));
  const lines = `${formatCount(n)} ${n === 1 ? 'line' : 'lines'}`;
  const head = o.more || o.loadingMore ? `The newest ${lines}` : n === 1 ? 'The only line in the range' : `All ${lines} in the range`;
  const span = n === 1 ? `, at ${to}` : `, ${from} to ${to}, newest first`;
  const folded = o.shownRows < n ? ` · repeats folded into ${formatCount(o.shownRows)} ${o.shownRows === 1 ? 'row' : 'rows'}` : '';
  const tail = o.loadingMore ? ' · loading older lines…' : o.more ? ' · scroll for older lines' : '';
  return `${head}${span}${folded}${tail}`;
}
