import { describe, expect, it } from 'vitest';
import { tablesInStatement } from '../sqlTables';

describe('tables a statement touches', () => {
  it('reads FROM, JOIN, comma lists and schemas', () => {
    expect(tablesInStatement('SELECT o.id FROM public.orders o, regions AS r JOIN customers c ON c.id = o.cid WHERE r.id = $1'))
      .toEqual(['public.orders', 'regions', 'customers']);
  });
  it('reads writes', () => {
    expect(tablesInStatement('INSERT INTO audit_log (a) VALUES ($1)')).toEqual(['audit_log']);
    expect(tablesInStatement('UPDATE "Users" SET n = $1 WHERE id = $2')).toEqual(['Users']);
    expect(tablesInStatement('DELETE FROM sessions WHERE expires < now()')).toEqual(['sessions']);
  });
  it('leaves out CTE names, subqueries, functions and words in strings', () => {
    expect(tablesInStatement("WITH recent AS (SELECT * FROM events WHERE kind = 'from users') SELECT * FROM recent JOIN accounts a ON true"))
      .toEqual(['events', 'accounts']);
    expect(tablesInStatement('SELECT * FROM (SELECT 1) s, generate_series(1, 10) g')).toEqual([]);
  });
  it('handles MySQL backticks', () => {
    expect(tablesInStatement('SELECT * FROM `shop`.`items` WHERE id = ?')).toEqual(['shop.items']);
  });
});
