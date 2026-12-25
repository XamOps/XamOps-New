import React from 'react';

/**
 * Renders an assistant answer: paragraphs, bullet lists, small tables, one metric strip and links to XamOps pages.
 * Builds React elements from a small Markdown subset and never sets HTML, so model output cannot inject markup.
 * Only in-app paths ("/cost") become links, opened through {@link onNavigate} so the drawer stays open; anything
 * else is shown as plain text.
 */

type Block =
  | { kind: 'p'; text: string }
  | { kind: 'ul'; items: string[] }
  | { kind: 'table'; header: string[]; rows: string[][] }
  | { kind: 'metrics'; items: { label: string; value: string }[] };

const MAX_TABLE_ROWS = 20;
const MAX_METRICS = 4;

function splitRow(line: string): string[] {
  return line.trim().replace(/^\|/, '').replace(/\|$/, '').split('|').map((c) => c.trim());
}

const isDivider = (line: string) => /^\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?\s*$/.test(line.trim());

export function parseAnswer(text: string): Block[] {
  const lines = (text ?? '').replace(/\r\n/g, '\n').split('\n');
  const blocks: Block[] = [];
  let metricsSeen = false;
  let para: string[] = [];
  const flush = () => {
    if (para.length) blocks.push({ kind: 'p', text: para.join(' ') });
    para = [];
  };
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    const trimmed = line.trim();
    if (/^```\s*metrics\s*$/i.test(trimmed)) {
      flush();
      const items: { label: string; value: string }[] = [];
      for (i++; i < lines.length && !/^```/.test(lines[i].trim()); i++) {
        const m = lines[i].match(/^\s*([^:]{1,40}):\s*(.+?)\s*$/);
        if (m) items.push({ label: m[1].trim(), value: m[2] });
      }
      // One strip per answer; a second block is shown as text so nothing is lost.
      if (!metricsSeen && items.length) blocks.push({ kind: 'metrics', items: items.slice(0, MAX_METRICS) });
      else if (items.length) blocks.push({ kind: 'p', text: items.map((x) => `${x.label}: ${x.value}`).join(' · ') });
      metricsSeen = true;
      continue;
    }
    if (/^```/.test(trimmed)) {
      // Other fenced blocks: keep the content as plain paragraphs.
      flush();
      const body: string[] = [];
      for (i++; i < lines.length && !/^```/.test(lines[i].trim()); i++) body.push(lines[i]);
      if (body.length) blocks.push({ kind: 'p', text: '`' + body.join(' ').trim() + '`' });
      continue;
    }
    if (trimmed.startsWith('|') && i + 1 < lines.length && isDivider(lines[i + 1])) {
      flush();
      const header = splitRow(trimmed);
      const rows: string[][] = [];
      for (i += 2; i < lines.length && lines[i].trim().startsWith('|'); i++) {
        if (rows.length < MAX_TABLE_ROWS) rows.push(splitRow(lines[i]));
      }
      i--;
      blocks.push({ kind: 'table', header, rows });
      continue;
    }
    const bullet = trimmed.match(/^(?:[-*]|\d+[.)])\s+(.*)$/);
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
    para.push(trimmed.replace(/^#{1,6}\s+/, ''));
  }
  flush();
  return blocks;
}

/** In-app path only: starts with one slash, no scheme, no protocol-relative "//". */
export function isAppPath(href: string): boolean {
  return /^\/(?!\/)[A-Za-z0-9\-._~/?=&%#:]*$/.test(href);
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

const NUMERIC = /^[-+]?[\d.,]+\s*(%|[A-Z]{3}|[a-zA-Z]{1,3})?$|^[$€£₹][\d.,]+/;

export const XamAiAnswer: React.FC<{ text: string; onNavigate: (path: string) => void }> = ({ text, onNavigate }) => {
  const blocks = parseAnswer(text);
  return (
    <div className="xai-answer">
      {blocks.map((b, i) => {
        switch (b.kind) {
          case 'p':
            return <p key={i}><Inline text={b.text} onNavigate={onNavigate} /></p>;
          case 'ul':
            return (
              <ul key={i}>
                {b.items.map((it, j) => <li key={j}><Inline text={it} onNavigate={onNavigate} /></li>)}
              </ul>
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
              </div>
            );
        }
      })}
    </div>
  );
};
