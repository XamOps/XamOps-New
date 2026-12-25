import { describe, expect, it } from 'vitest';
import type { CloudAccount } from '../../types/accountManager';
import { accessOf, costDataOf, healthOf, jenkinsHealthOf, relativeTime, shortId } from './accountHealth';

const account = (patch: Partial<CloudAccount>): CloudAccount => ({
  id: '123456789012',
  dbId: 1,
  name: 'Prod',
  provider: 'AWS',
  status: 'CONNECTED',
  ...patch,
});

describe('healthOf', () => {
  it('counts a GCP project with no billing table as needing action, not as connected', () => {
    const health = healthOf(account({ provider: 'GCP', id: 'acme-prod', billingSource: 'OWN_EXPORT' }));
    expect(health.status).toBe('action');
    expect(health.cost).toMatchObject({ label: 'Not set', state: 'missing' });
    expect(health.problem?.fix).toEqual({ kind: 'billing-table', label: 'Set billing table' });
  });

  it('treats a GCP project read from the reseller dataset as connected while the data catches up', () => {
    const waiting = healthOf(account({ provider: 'GCP', billingSource: 'XAMMER_CSP_DATASET', billingDataAvailable: false }));
    expect(waiting.status).toBe('connected');
    expect(waiting.cost.state).toBe('waiting');
    const reporting = healthOf(account({ provider: 'GCP', billingSource: 'XAMMER_CSP_DATASET', billingDataAvailable: true }));
    expect(reporting.cost).toMatchObject({ label: 'Xammer billing dataset', state: 'reporting' });
  });

  it('falls back to cspManaged when an older backend omits billingSource', () => {
    expect(costDataOf(account({ provider: 'GCP', cspManaged: true, billingDataAvailable: true })).label)
      .toBe('Xammer billing dataset');
    expect(costDataOf(account({ provider: 'GCP', billingExportTable: 'p.d.t' })).label).toBe('BigQuery billing export');
  });

  it('flags an Azure subscription without a cost export, and only when the backend says so', () => {
    const missing = healthOf(account({ provider: 'Azure', azureCostExportConfigured: false }));
    expect(missing.status).toBe('action');
    expect(missing.problem?.fix?.kind).toBe('azure-setup');
    expect(healthOf(account({ provider: 'Azure', azureCostExportConfigured: true })).status).toBe('connected');
    const unknown = healthOf(account({ provider: 'Azure' }));
    expect(unknown.status).toBe('connected');
    expect(unknown.cost.state).toBe('unknown');
  });

  it('names the AWS cost source, and reads an absent one as unknown', () => {
    expect(costDataOf(account({ awsBillingSource: 'OWN_CUR' })).label).toBe('Cost and Usage Report');
    expect(costDataOf(account({ awsBillingSource: 'COST_EXPLORER_ONLY' })).label).toBe('Cost Explorer API');
    expect(costDataOf(account({})).state).toBe('unknown');
  });

  it('offers verification for a failed or unfinished AWS connection', () => {
    const failed = healthOf(account({ status: 'FAILED' }));
    expect(failed.status).toBe('action');
    expect(failed.problem?.fix).toEqual({ kind: 'verify', label: 'Verify again' });
    const pending = healthOf(account({ status: 'PENDING', id: '' }));
    expect(pending.status).toBe('pending');
    expect(pending.problem?.fix).toEqual({ kind: 'verify', label: 'Finish setup' });
    expect(pending.cost).toMatchObject({ label: 'After setup', state: 'unknown' });
    expect(failed.cost).toMatchObject({ label: 'Not updating', state: 'unknown' });
  });
});

describe('accessOf', () => {
  it('uses one vocabulary for every provider', () => {
    expect(accessOf(account({ access: 'read-only' })).label).toBe('Read-only');
    expect(accessOf(account({ access: 'read-write' })).label).toBe('Read & write');
    expect(accessOf(account({ provider: 'Azure', access: 'Read' })).label).toBe('Read-only');
    expect(accessOf(account({ provider: 'Azure', access: 'Contributor' })).label).toBe('Read & write');
    expect(accessOf(account({ access: undefined })).label).toBe('Not recorded');
  });

  it('prefers what the GCP connect-time check found, and qualifies the Spot-only role', () => {
    expect(accessOf(account({ provider: 'GCP', access: 'read-write', gcpAccessType: 'READ_ONLY' })).label)
      .toBe('Read-only');
    const spot = accessOf(account({ provider: 'GCP', gcpAccessType: 'AUTOSPOTTING' }));
    expect(spot).toMatchObject({ key: 'read-write', label: 'Read & write', qualifier: 'Spot conversion only' });
    expect(spot.detail).toContain('convert');
  });
});

describe('jenkinsHealthOf', () => {
  it('needs action when outbound requests are blocked, with the reason', () => {
    const blocked = jenkinsHealthOf({ id: 1, jenkinsUrl: 'https://ci.example.com', username: 'svc', connectionStatus: 'BLOCKED', statusMessage: 'Points to a blocked internal address.' });
    expect(blocked).toMatchObject({ status: 'action', blocked: true, note: 'Points to a blocked internal address.' });
  });

  it('blocks an unsafe saved URL even when an older backend sends no status', () => {
    const blocked = jenkinsHealthOf({ id: 1, jenkinsUrl: 'http://xamops-service:8081/actuator/env?x=', username: 'svc' });
    expect(blocked.blocked).toBe(true);
    expect(blocked.note).toMatch(/unsupported format/);
  });

  it('reads a server that never synced as connected', () => {
    expect(jenkinsHealthOf({ id: 1, jenkinsUrl: 'https://ci.example.com', username: 'svc', connectionStatus: 'CONFIGURED' }))
      .toMatchObject({ status: 'connected', note: 'Not synced yet' });
  });
});

describe('formatting', () => {
  it('shortens long IDs and keeps short ones', () => {
    expect(shortId('3f2c9a41-7d0e-4b6a-9c58-21e7b4a0d913')).toBe('3f2c9a41…d913');
    expect(shortId('123456789012')).toBe('123456789012');
  });

  it('says how long ago something happened', () => {
    const now = new Date('2026-12-25T12:00:00Z');
    expect(relativeTime('2026-12-25T11:48:00Z', now)).toBe('12 min ago');
    expect(relativeTime('2026-12-25T09:00:00Z', now)).toBe('3 h ago');
    expect(relativeTime('not a date', now)).toBe('not a date');
  });
});
