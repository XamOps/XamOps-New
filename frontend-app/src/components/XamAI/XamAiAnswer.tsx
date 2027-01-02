import React, { useState } from 'react';
import { Check, Copy } from 'lucide-react';

/**
 * Renders an assistant answer from a small Markdown subset: paragraphs (line breaks kept), bullet and numbered lists,
 * tables, code blocks with Copy, one metric strip, a chart, item cards, a context line and follow-up questions.
 * Builds React elements and never sets HTML, so model output cannot inject markup. Only in-app paths ("/cost") become
 * links, opened through {@link onNavigate} so the drawer stays open; anything else is shown as plain text.
 */

export type Block =
  | { kind: 'p'; text: string }
  | { kind: 'ul'; items: string[] }
  | { kind: 'ol'; items: string[]; start: number }
  | { kind: 'table'; header: string[]; rows: string[][]; hidden: number }
  | { kind: 'metrics'; items: { label: string; value: string }[] }
  | { kind: 'code'; text: string }
  | { kind: 'context'; account?: string; period?: string }
  | { kind: 'chart'; type: 'bar' | 'line'; title: string; unit: string; points: { label: string; value: number }[] }
  | { kind: 'cards'; items: Card[] }
  | { kind: 'followups'; items: string[] };

export interface Card {
  kind: 'incident' | 'host' | 'spotgroup' | 'resource';
  title: string;
  status: string;
  path: string;
}

export const MAX_TABLE_ROWS = 20;
const MAX_METRICS = 4;
const MAX_CHART_POINTS = 12;
const MAX_CARDS = 5;
const MAX_FOLLOWUPS = 3;
const CARD_KINDS = new Set(['incident', 'host', 'spotgroup', 'resource']);
/** Pages a card may open: the same ones the system prompt lets XamAI link to. */
const CARD_PREFIXES = ['/sre', '/xampulse', '/autospotting', '/cloudlist', '/alerts', '/security', '/waste', '/rightsizing',
  '/azure-', '/cost', '/finops', '/cloudk8s', '/tickets', '/reservation', '/performance', '/cloudsitter', '/complianceops'];

function splitRow(line: string): string[] {
  return line.trim().replace(/^\|/, '').replace(/\|$/, '').split('|').map((c) => c.trim());
}

const isDivider = (line: string) => /^\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?\s*$/.test(line.trim());

/** Reads the lines of a fenced block until its closing fence; returns the lines and the index of the fence. */
function fenced(lines: string[], from: number): { body: string[]; end: number } {
  const body: string[] = [];
  let i = from;
  for (; i < lines.length && !/^```/.test(lines[i].trim()); i++) body.push(lines[i]);
  return { body, end: i };
}

function keyValues(body: string[]): { key: string; value: string }[] {
  const out: { key: string; value: string }[] = [];
  for (const line of body) {
    const m = line.match(/^\s*([^:]{1,60}):\s*(.+?)\s*$/);
    if (m) out.push({ key: m[1].trim(), value: m[2] });
  }
  return out;
}

function parseNumber(raw: string): number | null {
  const n = Number(raw.replace(/[^0-9.\-]/g, ''));
  return raw.trim() !== '' && Number.isFinite(n) ? n : null;
}

export function parseAnswer(text: string): Block[] {
  const lines = (text ?? '').replace(/\r\n/g, '\n').split('\n');
  const blocks: Block[] = [];
  const seen = new Set<string>();
  let para: string[] = [];
  const flush = () => {
    if (para.length) blocks.push({ kind: 'p', text: para.join('\n') });
    para = [];
  };
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    const trimmed = line.trim();
    const fence = trimmed.match(/^```\s*([a-z]*)\s*$/i);
    if (fence) {
      flush();
      const kind = fence[1].toLowerCase();
      const { body, end } = fenced(lines, i + 1);
      i = end;
      const once = (k: string) => {
        if (seen.has(k)) return false;
        seen.add(k);
        return true;
      };
      if (kind === 'metrics') {
        const items = keyValues(body).map(({ key, value }) => ({ label: key, value }));
        // One strip per answer; a second block is shown as text so nothing is lost.
        if (items.length && once('metrics')) blocks.push({ kind: 'metrics', items: items.slice(0, MAX_METRICS) });
        else if (items.length) blocks.push({ kind: 'p', text: items.map((x) => `${x.label}: ${x.value}`).join(' · ') });
      } else if (kind === 'context') {
        const kv = keyValues(body);
        const account = kv.find((x) => /^account/i.test(x.key))?.value;
        const period = kv.find((x) => /^period/i.test(x.key))?.value;
        if ((account || period) && once('context')) blocks.push({ kind: 'context', account, period });
      } else if (kind === 'chart') {
        const kv = keyValues(body);
        const get = (k: string) => kv.find((x) => x.key.toLowerCase() === k)?.value ?? '';
        const points = kv
          .filter((x) => !['type', 'title', 'unit'].includes(x.key.toLowerCase()))
          .map((x) => ({ label: x.key, value: parseNumber(x.value) }))
          .filter((p): p is { label: string; value: number } => p.value !== null)
          .slice(0, MAX_CHART_POINTS);
        if (points.length >= 2 && once('chart')) {
          blocks.push({ kind: 'chart', type: get('type') === 'line' ? 'line' : 'bar', title: get('title'), unit: get('unit'), points });
        }
      } else if (kind === 'cards') {
        const items: Card[] = [];
        for (const row of body) {
          const [k, title, status, path] = row.split('|').map((c) => c.trim());
          if (!k || !title || !path) continue;
          const card = { kind: k.toLowerCase(), title, status: status ?? '', path } as Card;
          if (CARD_KINDS.has(card.kind) && isCardPath(path)) items.push(card);
        }
        if (items.length && once('cards')) blocks.push({ kind: 'cards', items: items.slice(0, MAX_CARDS) });
      } else if (kind === 'followups') {
        const items = body.map((l) => l.replace(/^\s*(?:[-*]|\d+[.)])\s*/, '').trim()).filter((l) => l.length > 2 && l.length <= 140);
        if (items.length && once('followups')) blocks.push({ kind: 'followups', items: items.slice(0, MAX_FOLLOWUPS) });
      } else if (body.length) {
        blocks.push({ kind: 'code', text: body.join('\n').replace(/\s+$/, '') });
      }
      continue;
    }
    if (trimmed.startsWith('|') && i + 1 < lines.length && isDivider(lines[i + 1])) {
      flush();
      const header = splitRow(trimmed);
      const rows: string[][] = [];
      let hidden = 0;
      for (i += 2; i < lines.length && lines[i].trim().startsWith('|'); i++) {
        if (rows.length < MAX_TABLE_ROWS) rows.push(splitRow(lines[i]));
        else hidden++;
      }
      i--;
      blocks.push({ kind: 'table', header, rows, hidden });
      continue;
    }
    const numbered = trimmed.match(/^(\d+)[.)]\s+(.*)$/);
    if (numbered) {
      flush();
      const last = blocks[blocks.length - 1];
      if (last && last.kind === 'ol') last.items.push(numbered[2]);
      else blocks.push({ kind: 'ol', items: [numbered[2]], start: Number(numbered[1]) || 1 });
      continue;
    }
    const bullet = trimmed.match(/^[-*]\s+(.*)$/);
    if (bullet) {
      flush();
      const last = blocks[blocks.length - 1];
      if (last && last.kind === 'ul') last.items.push(bullet[1]);
      else blocks.push({ kind: 'ul', items: [bullet[1]] });
      continue;
    }
    if (!trimmed) {
      flush();
      continue;
    }
    const heading = trimmed.match(/^#{1,6}\s+(.*)$/);
    if (heading) {
      // A heading reads as its own short bold line, not glued onto the next sentence.
      flush();
      blocks.push({ kind: 'p', text: `**${heading[1].replace(/\*\*/g, '')}**` });
      continue;
    }
    para.push(trimmed);
  }
  flush();
  return blocks;
}

/** In-app path only: starts with one slash, no scheme, no protocol-relative "//". */
export function isAppPath(href: string): boolean {
  return /^\/(?!\/)[A-Za-z0-9\-._~/?=&%#:]*$/.test(href);
}

function isCardPath(path: string): boolean {
  return isAppPath(path) && !path.includes('..') && CARD_PREFIXES.some((p) => path === p || path.startsWith(p.endsWith('-') ? p : `${p}/`) || path.startsWith(`${p}?`));
}

const INLINE = /(\*\*[^*]+\*\*|`[^`]+`|\[[^\]]+\]\([^)\s]+\))/g;

function Inline({ text, onNavigate }: { text: string; onNavigate: (path: string) => void }) {
  const parts = text.split(INLINE).filter((p) => p !== '');
  return (
    <>
      {parts.map((part, i) => {
        if (part.startsWith('**') && part.endsWith('**')) return <strong key={i}>{part.slice(2, -2)}</strong>;
        if (part.startsWith('`') && part.endsWith('`')) return <code key={i} className="xai-code">{part.slice(1, -1)}</code>;
        const link = part.match(/^\[([^\]]+)\]\(([^)\s]+)\)$/);
        if (link) {
          const [, label, href] = link;
          if (!isAppPath(href)) return <React.Fragment key={i}>{label}</React.Fragment>;
          return (
            <a
              key={i}
              href={href}
              className="xai-link"
              onClick={(e) => {
                if (e.metaKey || e.ctrlKey || e.shiftKey || e.button !== 0) return; // let the browser open a tab
                e.preventDefault();
                onNavigate(href);
              }}
            >
              {label}
            </a>
          );
        }
        return <React.Fragment key={i}>{part}</React.Fragment>;
      })}
    </>
  );
}

/** A paragraph whose single line breaks stay line breaks. */
function Lines({ text, onNavigate }: { text: string; onNavigate: (path: string) => void }) {
  const lines = text.split('\n');
  return (
    <>
      {lines.map((l, i) => (
        <React.Fragment key={i}>
          {i > 0 && <br />}
          <Inline text={l} onNavigate={onNavigate} />
        </React.Fragment>
      ))}
    </>
  );
}

export async function copyText(text: string): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch {
    return false;
  }
}

function CodeBlock({ text }: { text: string }) {
  const [copied, setCopied] = useState(false);
  return (
    <div className="xai-codeblock">
      <button
        type="button"
        className="xai-codeblock__copy"
        aria-label={copied ? 'Copied' : 'Copy code'}
        onClick={async () => {
          if (await copyText(text)) {
            setCopied(true);
            window.setTimeout(() => setCopied(false), 1500);
          }
        }}
      >
        {copied ? <Check size={13} strokeWidth={2} /> : <Copy size={13} strokeWidth={1.75} />}
      </button>
      <pre><code>{text}</code></pre>
    </div>
  );
}

const fmt = (v: number) => (Math.abs(v) >= 1000 ? v.toLocaleString('en-US', { maximumFractionDigits: 0 }) : v.toLocaleString('en-US', { maximumFractionDigits: 2 }));

/** A small chart drawn in the drawer's own greys, with the largest bar or the last point in the accent. */
export function XamAiChart({ block }: { block: Extract<Block, { kind: 'chart' }> }) {
  const { points, unit, title, type } = block;
  const max = Math.max(...points.map((p) => p.value), 0) || 1;
  const summary = `${title || 'Chart'}: ${points.map((p) => `${p.label} ${fmt(p.value)}${unit ? ` ${unit}` : ''}`).join(', ')}`;
  if (type === 'line') {
    const w = 320;
    const h = 120;
    const pad = 8;
    const min = Math.min(...points.map((p) => p.value), 0);
    const span = max - min || 1;
    const x = (i: number) => pad + (i * (w - 2 * pad)) / Math.max(1, points.length - 1);
    const y = (v: number) => h - pad - ((v - min) / span) * (h - 2 * pad);
    const d = points.map((p, i) => `${i ? 'L' : 'M'}${x(i).toFixed(1)},${y(p.value).toFixed(1)}`).join(' ');
    const last = points[points.length - 1];
    return (
      <figure className="xai-chart" aria-label={summary} role="img">
        {title && <figcaption className="xai-chart__title">{title}</figcaption>}
        <svg viewBox={`0 0 ${w} ${h}`} className="xai-chart__svg" preserveAspectRatio="none" aria-hidden>
          <line x1={pad} x2={w - pad} y1={h - pad} y2={h - pad} className="xai-chart__axis" />
          <path d={d} className="xai-chart__line" fill="none" />
          {points.map((p, i) => (
            <circle key={p.label} cx={x(i)} cy={y(p.value)} r={i === points.length - 1 ? 3.5 : 2.5}
              className={i === points.length - 1 ? 'xai-chart__dot xai-chart__dot--hi' : 'xai-chart__dot'} />
          ))}
        </svg>
        <div className="xai-chart__ticks">
          <span>{points[0].label}</span>
          <span>{last.label}: <strong>{fmt(last.value)}{unit ? ` ${unit}` : ''}</strong></span>
        </div>
      </figure>
    );
  }
  const top = points.reduce((a, b) => (b.value > a.value ? b : a), points[0]);
  return (
    <figure className="xai-chart" aria-label={summary} role="img">
      {title && <figcaption className="xai-chart__title">{title}</figcaption>}
      <ul className="xai-bars" aria-hidden>
        {points.map((p) => (
          <li key={p.label} className="xai-bar">
            <span className="xai-bar__label" title={p.label}>{p.label}</span>
            <span className="xai-bar__track">
              <span className={p === top ? 'xai-bar__fill xai-bar__fill--hi' : 'xai-bar__fill'}
                style={{ width: `${Math.max(1.5, (Math.max(0, p.value) / max) * 100)}%` }} />
            </span>
            <span className="xai-bar__value">{fmt(p.value)}</span>
          </li>
        ))}
      </ul>
      {unit && <div className="xai-chart__unit">{unit}</div>}
    </figure>
  );
}

const CARD_LABEL: Record<Card['kind'], string> = { incident: 'Incident', host: 'Host', spotgroup: 'Spot group', resource: 'Resource' };

function statusTone(status: string): string {
  const s = status.toLowerCase();
  if (/(critical|down|open|failed|error|unhealthy|high)/.test(s)) return 'bad';
  if (/(warn|acked|degraded|paused|medium)/.test(s)) return 'warn';
  if (/(ok|healthy|resolved|active|running|low|done)/.test(s)) return 'ok';
  return 'neutral';
}

const NUMERIC = /^[-+]?[\d.,]+\s*(%|[A-Z]{3}|[a-zA-Z]{1,3})?$|^[$€£₹][\d.,]+/;

export const XamAiAnswer: React.FC<{
  text: string;
  onNavigate: (path: string) => void;
  /** Asks a follow-up question; when absent, follow-ups are not shown (only the newest answer offers them). */
  onAsk?: (question: string) => void;
}> = ({ text, onNavigate, onAsk }) => {
  const blocks = parseAnswer(text);
  return (
    <div className="xai-answer">
      {blocks.map((b, i) => {
        switch (b.kind) {
          case 'p':
            return <p key={i}><Lines text={b.text} onNavigate={onNavigate} /></p>;
          case 'ul':
            return (
              <ul key={i}>
                {b.items.map((it, j) => <li key={j}><Inline text={it} onNavigate={onNavigate} /></li>)}
              </ul>
            );
          case 'ol':
            return (
              <ol key={i} start={b.start}>
                {b.items.map((it, j) => <li key={j}><Inline text={it} onNavigate={onNavigate} /></li>)}
              </ol>
            );
          case 'code':
            return <CodeBlock key={i} text={b.text} />;
          case 'context':
            return (
              <div key={i} className="xai-scope" aria-label="What these figures cover">
                {b.account && <span><span className="xai-scope__k">Account</span> {b.account}</span>}
                {b.period && <span><span className="xai-scope__k">Period</span> {b.period}</span>}
              </div>
            );
          case 'metrics':
            return (
              <div key={i} className="xai-metrics" role="group" aria-label="Key figures">
                {b.items.map((m, j) => (
                  <div key={j} className="xai-metric">
                    <div className="xai-metric__label">{m.label}</div>
                    <div className="xai-metric__value">{m.value}</div>
                  </div>
                ))}
              </div>
            );
          case 'chart':
            return <XamAiChart key={i} block={b} />;
          case 'cards':
            return (
              <ul key={i} className="xai-cards" aria-label="Items in this answer">
                {b.items.map((c, j) => (
                  <li key={j}>
                    <a
                      href={c.path}
                      className="xai-card"
                      onClick={(e) => {
                        if (e.metaKey || e.ctrlKey || e.shiftKey || e.button !== 0) return;
                        e.preventDefault();
                        onNavigate(c.path);
                      }}
                    >
                      <span className="xai-card__kind">{CARD_LABEL[c.kind]}</span>
                      <span className="xai-card__title">{c.title}</span>
                      {c.status && <span className={`xai-card__status xai-card__status--${statusTone(c.status)}`}>{c.status}</span>}
                      <span className="xai-card__open">Open</span>
                    </a>
                  </li>
                ))}
              </ul>
            );
          case 'followups':
            if (!onAsk) return null;
            return (
              <div key={i} className="xai-followups" role="group" aria-label="Follow-up questions">
                {b.items.map((q) => (
                  <button key={q} type="button" className="xai-followup" onClick={() => onAsk(q)}>{q}</button>
                ))}
              </div>
            );
          case 'table':
            return (
              <div key={i} className="xai-table-wrap">
                <table className="xai-table">
                  <thead>
                    <tr>{b.header.map((h, j) => <th key={j}>{h}</th>)}</tr>
                  </thead>
                  <tbody>
                    {b.rows.map((r, j) => (
                      <tr key={j}>
                        {b.header.map((_, k) => (
                          <td key={k} className={NUMERIC.test(r[k] ?? '') ? 'xai-num' : undefined}>
                            <Inline text={r[k] ?? ''} onNavigate={onNavigate} />
                          </td>
                        ))}
                      </tr>
                    ))}
                  </tbody>
                </table>
                {b.hidden > 0 && (
                  <div className="xai-table-more">and {b.hidden} more {b.hidden === 1 ? 'row' : 'rows'}</div>
                )}
              </div>
            );
        }
        return null;
      })}
    </div>
  );
};

/** The answer as plain text for Copy: the model's text without the follow-up and context blocks. */
export function answerAsText(text: string): string {
  return (text ?? '').replace(/```(followups|context|cards)[\s\S]*?```/gi, '').replace(/\n{3,}/g, '\n\n').trim();
}
