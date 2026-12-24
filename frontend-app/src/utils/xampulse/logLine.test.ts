import { describe, expect, it } from 'vitest';
import { FOLD_GAP_MS, foldLogRows, logListSummary, logTemplate, loggedTenant, parseLogBody, redactionParts, shortLogger } from './logLine';
import type { XpLogRow, XpSeverity } from '../../types/xampulse';

const T0 = Date.parse('2026-12-24T07:47:58.304Z');
let n = 0;
const row = (body: string, atMs: number, o: Partial<XpLogRow> = {}): XpLogRow => ({
  id: `r${n++}`, ts: new Date(atMs).toISOString(), accountId: 1, region: 'ap-south-1', instanceId: 'i-0876d62ee4951df1a', service: 'xamops-service',
  source: 'docker', severity: 'WARN' as XpSeverity, body, attrs: {}, ...o,
});

describe('parseLogBody', () => {
  it("takes XamOps' own prefix off: time, tenant, thread, level and logger", () => {
    const body = '2026-12-24 13:17:58.304 [NO-TENANT] [org.springframework.kafka.KafkaListenerEndpointContainer#0-0-C-1] WARN  o.apache.kafka.clients.NetworkClient - [Consumer clientId=consumer-xamops-1, groupId=xamops] Node -1 disconnected.';
    expect(parseLogBody(body)).toEqual({
      prefix: '2026-12-24 13:17:58.304 [NO-TENANT] [org.springframework.kafka.KafkaListenerEndpointContainer#0-0-C-1] WARN  o.apache.kafka.clients.NetworkClient - ',
      logger: 'o.apache.kafka.clients.NetworkClient', thread: 'org.springframework.kafka.KafkaListenerEndpointContainer#0-0-C-1', tenant: 'NO-TENANT',
      message: '[Consumer clientId=consumer-xamops-1, groupId=xamops] Node -1 disconnected.', fields: [], format: 'app',
    });
  });

  it('reads the shorter pattern without brackets, and Spring Boot\'s default', () => {
    expect(parseLogBody('2026-12-24 13:17:58 INFO  c.x.billops.InvoiceJob - 12 invoices sent')).toMatchObject({ logger: 'c.x.billops.InvoiceJob', thread: undefined, tenant: undefined, message: '12 invoices sent', format: 'app' });
    expect(parseLogBody('2026-12-24T13:17:58.304+05:30  INFO 1 --- [xamops] [           main] o.s.b.StartupInfoLogger                  : Started in 9.1 s'))
      .toMatchObject({ logger: 'o.s.b.StartupInfoLogger', thread: 'main', message: 'Started in 9.1 s', format: 'app' });
  });

  it('keeps a stack trace in the message', () => {
    const p = parseLogBody('2026-12-24 13:17:58.304 [acme] [http-nio-8080-exec-3] ERROR c.x.c.PaymentGateway - payment failed\njava.net.SocketTimeoutException: Read timed out\n\tat java.base/sun.nio.ch.NioSocketImpl.timedRead');
    expect(p.message).toBe('payment failed\njava.net.SocketTimeoutException: Read timed out\n\tat java.base/sun.nio.ch.NioSocketImpl.timedRead');
    expect(p.tenant).toBe('acme');
  });

  it('shows a JSON line by its msg, then its other keys in the order written', () => {
    const p = parseLogBody('{"level":"warn","ts":"2026-12-24T07:47:53.640Z","caller":"exporterhelper/queue_sender.go:128","msg":"sending queue is 82% full","exporter":"otlp/clickhouse","queue":{"size":8200}}');
    expect(p).toEqual({ prefix: '', logger: undefined, thread: undefined, message: 'sending queue is 82% full', fields: [['caller', 'exporterhelper/queue_sender.go:128'], ['exporter', 'otlp/clickhouse'], ['queue', '{"size":8200}']], format: 'json' });
    // JSON without a message is shown as written.
    expect(parseLogBody('{"a":1}').format).toBe('plain');
  });

  it('shows a logfmt line by its msg, unwrapping one level when the msg is logfmt itself (pmm-client)', () => {
    const p = parseLogBody('time="2026-12-24T07:47:57.026+00:00" level=info msg="ts=2026-12-24T07:47:57.026Z caller=percona_exporter.go:86 msg=\\"Excluded databases\\" databases=\\"[template0 template1]\\"" component=agent-process-runner');
    expect(p).toEqual({ prefix: '', message: 'Excluded databases', fields: [['caller', 'percona_exporter.go:86'], ['databases', '[template0 template1]'], ['component', 'agent-process-runner']], format: 'logfmt' });
  });

  it('leaves plain lines alone, even with a dash or an equals sign in them', () => {
    for (const body of ['Finished refresh-policy-routes@ens5.service - Refresh policy routes for ens5.', 'No addresses found for ens5', 'retry=3 after timeout', '13:17:58 INFO not a full date - so left alone']) {
      expect(parseLogBody(body)).toEqual({ prefix: '', message: body, fields: [], format: 'plain' });
    }
  });
});

describe('the small helpers', () => {
  it("names a logger by its class, and a tenant only when one was logged", () => {
    expect(shortLogger('o.apache.kafka.clients.NetworkClient')).toBe('NetworkClient');
    expect(shortLogger('main')).toBe('main');
    expect([loggedTenant('NO-TENANT'), loggedTenant(undefined), loggedTenant('-'), loggedTenant('acme')]).toEqual([null, null, null, 'acme']);
  });

  it('splits out what the agent hid, by kind', () => {
    expect(redactionParts('reset link sent to [REDACTED_EMAIL], card [REDACTED_CARD] and token=[REDACTED]')).toEqual([
      'reset link sent to ', { hidden: 'email' }, ', card ', { hidden: 'card number' }, ' and token=', { hidden: 'secret' },
    ]);
    expect(redactionParts('[REDACTED_PHONE_NUMBER]')).toEqual([{ hidden: 'phone number' }]);
    expect(redactionParts('nothing hidden')).toEqual(['nothing hidden']);
  });

  it('blanks the parts of a message that change between repeats', () => {
    expect(logTemplate(row('2026-12-24 13:17:58.304 [NO-TENANT] [t-1] WARN c.x.Ledger - write timed out after 5000 ms (order 48211, trace 4bf92f3577b34da6)', T0)))
      .toBe('write timed out after # ms (order #, trace #)');
  });
});

describe('foldLogRows', () => {
  const kafka = (s: number, o: Partial<XpLogRow> = {}) => row('2026-12-24 13:17:58.304 [NO-TENANT] [kafka-1] WARN o.a.k.NetworkClient - Node -1 disconnected.', T0 - s * 1000, o);
  const info = (s: number, msg: string) => row(msg, T0 - s * 1000, { severity: 'INFO', service: 'systemd', instanceId: 'i-09e0d0e2039cce0aa' });

  it('folds repeats into the newest of them, with how many and from when to when, keeping the lines between in order', () => {
    const rows = [kafka(0), info(1, 'Finished refresh'), kafka(2), info(3, 'Deactivated successfully.'), kafka(4)];
    const out = foldLogRows(rows);
    expect(out.map((it) => [it.row.id, it.repeat?.count ?? 1])).toEqual([[rows[0].id, 3], [rows[1].id, 1], [rows[3].id, 1]]);
    expect(out[0].repeat).toEqual({ count: 3, oldestTs: rows[4].ts, newestTs: rows[0].ts });
    expect(out[1].repeat).toBeUndefined();
  });

  it('does not fold lines from another host, service or container, or at another level', () => {
    const rows = [kafka(0), kafka(1, { instanceId: 'i-other' }), kafka(2, { service: 'billops' }), kafka(3, { containerId: 'c2' }), kafka(4, { severity: 'ERROR' })];
    expect(foldLogRows(rows).every((it) => !it.repeat)).toBe(true);
  });

  it('starts a new row after a quiet minute, and follows a loop for as long as it keeps going', () => {
    const gap = FOLD_GAP_MS / 1000;
    expect(foldLogRows([kafka(0), kafka(gap + 1)]).map((it) => it.repeat?.count ?? 1)).toEqual([1, 1]);
    // Every line within a minute of the one before: one row, however long the loop ran.
    const loop = Array.from({ length: 10 }, (_, i) => kafka(i * 50));
    expect(foldLogRows(loop).map((it) => it.repeat?.count ?? 1)).toEqual([10]);
  });
});

describe('logListSummary', () => {
  const rows = [row('a', T0), row('b', T0 - 60_000), row('c', T0 - 33 * 60_000 - 55_000)];
  const at = (ms: number) => new Date(ms).toTimeString().slice(0, 8);

  it('says how many lines, from when to when, and whether older ones are still to load', () => {
    expect(logListSummary({ rows, shownRows: 3, more: true, loadingMore: false })).toBe(`The newest 3 lines, ${at(T0 - 33 * 60_000 - 55_000)} to ${at(T0)}, newest first · scroll for older lines`);
    expect(logListSummary({ rows, shownRows: 3, more: true, loadingMore: true })).toMatch(/^The newest 3 lines, .* · loading older lines…$/);
    expect(logListSummary({ rows, shownRows: 2, more: false, loadingMore: false })).toBe(`All 3 lines in the range, ${at(T0 - 33 * 60_000 - 55_000)} to ${at(T0)}, newest first · repeats folded into 2 rows`);
    expect(logListSummary({ rows: [rows[0]], shownRows: 1, more: false, loadingMore: false })).toBe(`The only line in the range, at ${at(T0)}`);
    expect(logListSummary({ rows: [], shownRows: 0, more: false, loadingMore: false })).toBe('No lines');
  });

  it('dates both ends when the lines span midnight', () => {
    const late = new Date(2026, 11, 23, 23, 58, 10).getTime();
    const early = new Date(2026, 11, 24, 0, 2, 0).getTime();
    expect(logListSummary({ rows: [row('a', early), row('b', late)], shownRows: 2, more: false, loadingMore: false }))
      .toMatch(/^All 2 lines in the range, Dec 23 23:58:10 to Dec 24 00:02:00, newest first$/);
  });
});
