import { describe, expect, it } from 'vitest';
import { isAzureAccount, isAzureHost } from './hostIds';
import { SECTIONS, sectionsFor } from '../../pages/xampulse/HostPage';

describe('host ids', () => {
  it('tells an Azure VM from an EC2 instance as the server writes them', () => {
    expect(isAzureHost('az-aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee')).toBe(true);
    expect(isAzureHost('i-0123456789abcdef0')).toBe(false);
    expect(isAzureHost('az-AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE')).toBe(false); // the server lower-cases vmIds
    expect(isAzureHost('az-not-a-guid')).toBe(false);
  });

  it('treats an account without a provider as AWS', () => {
    expect(isAzureAccount({ provider: 'AZURE' })).toBe(true);
    expect(isAzureAccount({ provider: 'AWS' })).toBe(false);
    expect(isAzureAccount({})).toBe(false);
    expect(isAzureAccount(undefined)).toBe(false);
  });

  it('gives an Azure VM every host section but AWS', () => {
    expect(sectionsFor('i-0123456789abcdef0')).toBe(SECTIONS);
    const azure = sectionsFor('az-aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee').map((s) => s.id);
    expect(azure).not.toContain('aws');
    expect(azure).toHaveLength(SECTIONS.length - 1);
  });
});
