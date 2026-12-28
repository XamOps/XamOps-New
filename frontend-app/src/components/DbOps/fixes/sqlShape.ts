/**
 * Just enough SQL reading to propose a candidate index from a normalised statement digest
 * (pg_stat_statements text with $1 placeholders, or a MySQL digest with ? and backticks).
 *
 * It only answers when the statement is simple enough to be sure: AND-only WHERE clauses, bare
 * columns on the left of each predicate, and an unambiguous owner table for every column. Anything
 * else returns null and the fix falls back to "run EXPLAIN" instead of guessing DDL.
 */

const KEYWORDS = new Set([
  'where', 'left', 'right', 'inner', 'outer', 'full', 'cross', 'join', 'on', 'group', 'order', 'limit',
  'offset', 'having', 'union', 'set', 'values', 'returning', 'for', 'using', 'natural', 'lateral', 'window',
]);

export interface TableRef { schema?: string; table: string; alias?: string; joinOn?: string }

export interface StatementShape {
  kind: 'select' | 'update' | 'delete';
  tables: TableRef[];
  where: string | null;
}

const unquote = (s: string) => s.replace(/^[`"]|[`"]$/g, '');

/** Collapses whitespace, strips comments and normalises MySQL digest spacing ("NOW ( )"). */
export function normaliseSql(sql: string): string {
  return sql
    .replace(/--[^\n]*/g, ' ')
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
    .replace(/\s+/g, ' ')
    .replace(/\s*\(\s*/g, '(')
    .replace(/\s*\)/g, ')')
    .replace(/\s*,\s*/g, ', ')
    .trim();
}

const NAME = '(?:`[^`]+`|"[^"]+"|[A-Za-z_][A-Za-z0-9_$]*)';
const TABLE_RE = `(${NAME}(?:\\.${NAME})?)`;
const ALIAS_RE = `(?:\\s+(?:AS\\s+)?(${NAME}))?`;

function tableRef(qualified: string, alias?: string, joinOn?: string): TableRef {
  const parts = qualified.split('.').map(unquote);
  const a = alias ? unquote(alias) : undefined;
  return {
    schema: parts.length > 1 ? parts[0] : undefined,
    table: parts[parts.length - 1],
    alias: a && !KEYWORDS.has(a.toLowerCase()) ? a : undefined,
    joinOn,
  };
}

/** The tables a statement reads or writes, with aliases and JOIN conditions, plus its WHERE text. */
export function parseStatement(sqlText: string): StatementShape | null {
  const sql = normaliseSql(sqlText);
  const tables: TableRef[] = [];
  let kind: StatementShape['kind'];

  const upd = new RegExp(`^UPDATE\\s+${TABLE_RE}${ALIAS_RE}\\s+SET\\b`, 'i').exec(sql);
  const del = new RegExp(`^DELETE\\s+FROM\\s+${TABLE_RE}${ALIAS_RE}`, 'i').exec(sql);
  if (upd) {
    kind = 'update';
    tables.push(tableRef(upd[1], upd[2]));
  } else if (del) {
    kind = 'delete';
    tables.push(tableRef(del[1], del[2]));
  } else if (/^SELECT\b/i.test(sql)) {
    kind = 'select';
    // Subqueries and CTEs: too much to reason about safely.
    if ((sql.match(/\bSELECT\b/gi) ?? []).length > 1 || /^WITH\b/i.test(sql)) return null;
    const from = new RegExp(`\\bFROM\\s+${TABLE_RE}${ALIAS_RE}`, 'i').exec(sql);
    if (!from) return null;
    // Comma joins ("FROM a, b") are rare in app SQL and ambiguous here.
    const afterFrom = sql.slice(from.index + from[0].length);
    if (/^\s*,/.test(afterFrom)) return null;
    tables.push(tableRef(from[1], from[2]));
    const joinRe = new RegExp(`\\bJOIN\\s+${TABLE_RE}${ALIAS_RE}\\s+ON\\s+(.+?)(?=\\s+(?:LEFT|RIGHT|INNER|FULL|CROSS)?\\s*(?:OUTER\\s+)?JOIN\\b|\\s+WHERE\\b|\\s+GROUP\\s+BY\\b|\\s+ORDER\\s+BY\\b|\\s+LIMIT\\b|$)`, 'gi');
    let m: RegExpExecArray | null;
    while ((m = joinRe.exec(sql)) !== null) tables.push(tableRef(m[1], m[2], m[3]));
  } else {
    return null;
  }

  const w = /\bWHERE\s+(.+?)(?=\s+GROUP\s+BY\b|\s+ORDER\s+BY\b|\s+LIMIT\b|\s+RETURNING\b|\s+FOR\s+UPDATE\b|$)/i.exec(sql);
  return { kind, tables, where: w ? w[1] : null };
}

type Op = 'eq' | 'range';
interface Predicate { owner?: string; column: string; op: Op; otherColumn?: { owner?: string; column: string } }

const COLUMN_RE = new RegExp(`^(?:(${NAME})\\.)?(${NAME})$`);

/** Splits an AND-only condition into simple column predicates; null when it has OR or subqueries. */
export function parsePredicates(condition: string): Predicate[] | null {
  if (/\bOR\b/i.test(condition) || /\bSELECT\b/i.test(condition)) return null;
  let c = condition
    .replace(/\bNOT\s+IN\s*\([^()]*\)/gi, '<> $')          // NOT IN: not index-friendly
    .replace(/\bIN\s*\([^()]*\)/gi, '= $')                   // IN (...) behaves like equality
    .replace(/\bBETWEEN\s+(\S+)\s+AND\s+(\S+)/gi, '>= $');   // BETWEEN a AND b is a range
  // Function calls with no nested parentheses (NOW(), $1::date, lower(x)) become opaque values.
  for (let i = 0; i < 3; i++) c = c.replace(/\b[A-Za-z_][A-Za-z0-9_]*\([^()]*\)/g, '$fn');
  if (c.includes('(') || c.includes(')')) {
    // Only grouping parentheses are left; peel one outer pair, otherwise give up.
    const t = c.trim();
    if (t.startsWith('(') && t.endsWith(')') && !t.slice(1, -1).includes('(')) c = t.slice(1, -1);
    else return null;
  }
  const out: Predicate[] = [];
  for (const raw of c.split(/\s+AND\s+/i)) {
    const m = /^(.+?)\s*(<=|>=|<>|!=|=|<|>|\bLIKE\b|\bIS\b)\s*(.+)$/i.exec(raw.trim());
    if (!m) continue;
    const left = COLUMN_RE.exec(m[1].trim());
    if (!left) continue; // function-wrapped or expression on the left: no plain index helps
    const op = m[2].toUpperCase();
    if (op === '<>' || op === '!=' || op === 'LIKE' || op === 'IS') continue;
    const right = COLUMN_RE.exec(m[3].trim());
    const isColumnRight = !!right && !/^\$\d+$|^\?$|^'/.test(m[3].trim()) && !/^\d/.test(m[3].trim())
      && !/^(TRUE|FALSE|NULL|\$fn)$/i.test(m[3].trim());
    out.push({
      owner: left[1] ? unquote(left[1]) : undefined,
      column: unquote(left[2]),
      op: op === '=' ? 'eq' : 'range',
      otherColumn: isColumnRight && right ? { owner: right[1] ? unquote(right[1]) : undefined, column: unquote(right[2]) } : undefined,
    });
  }
  return out;
}

export interface CandidateIndex { schema?: string; table: string; columns: string[] }

/**
 * Candidate index for `targetTable` in `sqlText`: equality columns first (in the order they
 * appear), then one range column, at most three. Null when the statement does not reference the
 * table or a column's owner is ambiguous.
 */
export function candidateIndex(sqlText: string, targetTable?: string): CandidateIndex | null {
  const shape = parseStatement(sqlText);
  if (!shape) return null;
  const target = targetTable
    ? shape.tables.find(t => t.table.toLowerCase() === targetTable.toLowerCase())
    : shape.tables.length === 1 ? shape.tables[0] : undefined;
  if (!target) return null;
  const names = new Set([target.table.toLowerCase(), ...(target.alias ? [target.alias.toLowerCase()] : [])]);
  const singleTable = shape.tables.length === 1;
  const owns = (owner?: string) => (owner ? names.has(owner.toLowerCase()) : singleTable);

  const eq: string[] = [];
  const range: string[] = [];
  const add = (list: string[], col: string) => { if (!eq.includes(col) && !range.includes(col)) list.push(col); };

  // JOIN ... ON: the joined table is looked up by its join key.
  if (target.joinOn) {
    const on = parsePredicates(target.joinOn);
    if (!on) return null;
    for (const p of on) {
      if (p.otherColumn && owns(p.otherColumn.owner) && !owns(p.owner)) add(eq, p.otherColumn.column);
      else if (owns(p.owner) && p.op === 'eq') add(eq, p.column);
    }
  }
  if (shape.where) {
    const preds = parsePredicates(shape.where);
    if (!preds) return null;
    for (const p of preds) {
      if (!p.owner && !singleTable) return null; // unqualified column in a join: owner unknown
      if (p.otherColumn) {
        // Implicit join written in WHERE: index this table's side of it.
        if (owns(p.owner) && !owns(p.otherColumn.owner)) add(eq, p.column);
        else if (owns(p.otherColumn.owner) && !owns(p.owner)) add(eq, p.otherColumn.column);
        continue;
      }
      if (!owns(p.owner)) continue;
      add(p.op === 'eq' ? eq : range, p.column);
    }
  }
  const columns = [...eq, ...range.slice(0, 1)].slice(0, 3);
  if (columns.length === 0) return null;
  return { schema: target.schema, table: target.table, columns };
}

/** Lower-case identifiers stay bare; anything else is quoted for the target engine. */
export function quoteIdent(name: string, engine: 'postgres' | 'mysql'): string {
  if (/^[a-z_][a-z0-9_]*$/.test(name)) return name;
  return engine === 'mysql' ? `\`${name.replace(/`/g, '``')}\`` : `"${name.replace(/"/g, '""')}"`;
}

/** idx_<table>_<cols>, trimmed to PostgreSQL's 63-byte identifier limit. */
export function indexName(table: string, columns: string[]): string {
  const raw = `idx_${table}_${columns.join('_')}`.toLowerCase().replace(/[^a-z0-9_]/g, '_');
  return raw.slice(0, 63);
}
