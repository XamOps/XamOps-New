/**
 * The tables a statement reads or writes, read from its text: names after FROM, JOIN, UPDATE,
 * INTO and DELETE FROM, including comma lists in FROM. It is a reading of the text, not a parse:
 * CTE names declared with WITH are left out, subqueries are skipped, and functions in FROM
 * (generate_series(...)) are not tables. Names come back without quotes, schema kept when given.
 */
const KEYWORD_STOP = new Set([
  'where', 'on', 'using', 'group', 'order', 'limit', 'offset', 'having', 'window', 'union', 'intersect',
  'except', 'returning', 'set', 'values', 'select', 'join', 'inner', 'left', 'right', 'full', 'cross',
  'natural', 'lateral', 'as', 'for', 'into', 'default', 'only', 'lock', 'fetch', 'with', 'and', 'or',
  'when', 'then', 'else', 'end', 'from', 'outer', 'straight_join', 'partition', 'tablesample',
]);

const IDENT = String.raw`(?:"(?:[^"]|"")+"|\x60[^\x60]+\x60|[A-Za-z_][A-Za-z0-9_$]*)`;
const QUALIFIED = new RegExp(String.raw`^\s*(${IDENT}(?:\s*\.\s*${IDENT}){0,2})`);

function unquote(part: string): string {
  const p = part.trim();
  if (p.startsWith('"') && p.endsWith('"')) return p.slice(1, -1).replace(/""/g, '"');
  if (p.startsWith('`') && p.endsWith('`')) return p.slice(1, -1);
  return p.toLowerCase() === p ? p : p.toLowerCase();
}

function normalise(name: string): string {
  return name.split(/\s*\.\s*/).map(unquote).join('.');
}

export function tablesInStatement(sql: string): string[] {
  if (!sql) return [];
  // Drop string literals and comments so their words are not read as names.
  const text = sql
    .replace(/--[^\n]*/g, ' ')
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
    .replace(/'(?:[^']|'')*'/g, "''");
  const ctes = new Set<string>();
  for (const m of text.matchAll(new RegExp(String.raw`(?:\bwith\s+(?:recursive\s+)?|,\s*)(${IDENT})\s+as\s*(?:not\s+)?(?:materialized\s*)?\(`, 'gi'))) {
    ctes.add(normalise(m[1]).toLowerCase());
  }
  const found: string[] = [];
  const add = (raw: string) => {
    const name = normalise(raw);
    const key = name.toLowerCase();
    if (!name || KEYWORD_STOP.has(key) || ctes.has(key) || /^\$?\d+$/.test(name)) return;
    if (!found.some(f => f.toLowerCase() === key)) found.push(name);
  };
  const re = /\b(from|join|update|into|delete\s+from)\b/gi;
  let m: RegExpExecArray | null;
  while ((m = re.exec(text)) !== null) {
    let rest = text.slice(m.index + m[0].length);
    const isFrom = m[1].toLowerCase() === 'from' || m[1].toLowerCase().startsWith('delete');
    rest = rest.replace(/^\s*(?:only\s+|lateral\s+)?/i, '');
    for (let guard = 0; guard < 20; guard++) {
      if (rest.trimStart().startsWith('(')) break; // subquery or VALUES list
      const q = QUALIFIED.exec(rest);
      if (!q) break;
      const after = rest.slice(q[0].length);
      // In FROM/JOIN a name followed by ( is a function, e.g. generate_series(...); after INTO it is a column list.
      if (m[1].toLowerCase() !== 'into' && /^\s*\(/.test(after)) break;
      add(q[1]);
      if (!isFrom) break;
      // FROM a x, b y: skip an optional alias, then continue after a comma.
      const tail = after.replace(new RegExp(String.raw`^\s*(?:as\s+)?(?!(?:where|on|join|inner|left|right|full|cross|natural|group|order|limit|union|having|window|returning|for)\b)${IDENT}`, 'i'), '');
      const comma = /^\s*,/.exec(tail);
      if (!comma) break;
      rest = tail.slice(comma[0].length).replace(/^\s*(?:only\s+|lateral\s+)?/i, '');
    }
  }
  return found;
}
