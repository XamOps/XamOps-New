import { describe, it, expect } from 'vitest';
import { candidateIndex, indexName, parsePredicates, quoteIdent } from '../sqlShape';

describe('candidateIndex', () => {
  it('puts equality columns before the range column', () => {
    expect(candidateIndex('DELETE FROM audit_logs WHERE created_at < $1 AND tenant_id = $2'))
      .toEqual({ schema: undefined, table: 'audit_logs', columns: ['tenant_id', 'created_at'] });
  });

  it('treats IN lists as equality and ignores the SET clause', () => {
    expect(candidateIndex('UPDATE orders SET status = $1, updated_at = NOW() WHERE tenant_id = $2 AND status IN ($3, $4) AND created_at < $5')?.columns)
      .toEqual(['tenant_id', 'status', 'created_at']);
  });

  it('reads BETWEEN as a range', () => {
    expect(candidateIndex('SELECT COUNT(*), SUM(cost) FROM billing_entries WHERE account_id = $1 AND month BETWEEN $2 AND $3 GROUP BY service_name')?.columns)
      .toEqual(['account_id', 'month']);
  });

  it('indexes a joined table by its join key', () => {
    const q = 'SELECT r.*, t.name AS tag_name FROM cloud_resources r LEFT JOIN resource_tags t ON r.id = t.resource_id WHERE r.account_id = $1 AND r.status = $2';
    expect(candidateIndex(q, 'resource_tags')?.columns).toEqual(['resource_id']);
    expect(candidateIndex(q, 'cloud_resources')?.columns).toEqual(['account_id', 'status']);
  });

  it('keeps ORDER BY and LIMIT out of the WHERE clause', () => {
    const q = 'SELECT u.*, p.* FROM users u LEFT JOIN profiles p ON u.id = p.user_id WHERE u.status = $1 AND u.created_at > $2 ORDER BY u.created_at DESC LIMIT $3';
    expect(candidateIndex(q, 'users')?.columns).toEqual(['status', 'created_at']);
    expect(candidateIndex(q, 'profiles')?.columns).toEqual(['user_id']);
  });

  it('reads MySQL digests (backticks, ?, spaced function calls)', () => {
    expect(candidateIndex('SELECT * FROM `sessions` WHERE `user_id` = ? AND `expires_at` > NOW ( ) AND `revoked` = ?')?.columns)
      .toEqual(['user_id', 'revoked', 'expires_at']);
  });

  it('gives up rather than guessing', () => {
    expect(candidateIndex('SELECT * FROM users WHERE status = $1 OR email = $2')).toBeNull();
    expect(candidateIndex('SELECT * FROM users WHERE id IN (SELECT user_id FROM orders)')).toBeNull();
    expect(candidateIndex('SELECT * FROM a JOIN b ON a.id = b.a_id WHERE status = $1', 'a')).toBeNull();
    expect(candidateIndex('INSERT INTO t (a) VALUES ($1)')).toBeNull();
    expect(candidateIndex('SELECT * FROM users WHERE lower(email) = $1')).toBeNull();
    expect(candidateIndex('SELECT * FROM users', 'orders')).toBeNull();
  });

  it('caps at three columns', () => {
    expect(candidateIndex('SELECT * FROM t WHERE a = $1 AND b = $2 AND c = $3 AND d = $4')?.columns).toEqual(['a', 'b', 'c']);
  });
});

describe('parsePredicates', () => {
  it('skips predicates no plain index helps', () => {
    expect(parsePredicates('a <> $1 AND b LIKE $2 AND c IS NULL AND d = $3')?.map(p => p.column)).toEqual(['d']);
  });
});

describe('identifiers', () => {
  it('quotes only when needed', () => {
    expect(quoteIdent('orders', 'postgres')).toBe('orders');
    expect(quoteIdent('Orders', 'postgres')).toBe('"Orders"');
    expect(quoteIdent('order items', 'mysql')).toBe('`order items`');
  });

  it('builds index names within the 63-byte limit', () => {
    expect(indexName('audit_logs', ['tenant_id', 'created_at'])).toBe('idx_audit_logs_tenant_id_created_at');
    expect(indexName('t'.repeat(60), ['c'.repeat(20)]).length).toBe(63);
  });
});
