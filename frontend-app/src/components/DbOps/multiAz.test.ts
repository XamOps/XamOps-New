import { describe, it, expect } from 'vitest';
import { isAwsMultiAz, isAzureHa, isGcpHa, isHaEnabled } from './multiAz';

describe('isAwsMultiAz', () => {
  it('treats only the string "Yes" as Multi-AZ (the non-empty "No" must not be truthy)', () => {
    expect(isAwsMultiAz('Yes')).toBe(true);
    expect(isAwsMultiAz('No')).toBe(false);
    expect(isAwsMultiAz('')).toBe(false);
    expect(isAwsMultiAz(null)).toBe(false);
    expect(isAwsMultiAz(undefined)).toBe(false);
  });
});

describe('isAzureHa', () => {
  it('maps the Azure zone-redundant value to HA, not the GCP "REGIONAL" value', () => {
    expect(isAzureHa('ZoneRedundant')).toBe(true);
    expect(isAzureHa('None')).toBe(false);
    expect(isAzureHa('REGIONAL')).toBe(false);
    expect(isAzureHa(null)).toBe(false);
  });
});

describe('isGcpHa', () => {
  it('maps only REGIONAL to HA', () => {
    expect(isGcpHa('REGIONAL')).toBe(true);
    expect(isGcpHa('ZONAL')).toBe(false);
    expect(isGcpHa('Yes')).toBe(false);
    expect(isGcpHa(undefined)).toBe(false);
  });
});

describe('isHaEnabled', () => {
  it('reads each cloud with its own vocabulary', () => {
    expect(isHaEnabled('aws', 'Yes')).toBe(true);
    expect(isHaEnabled('aws', 'No')).toBe(false);
    expect(isHaEnabled('gcp', 'REGIONAL')).toBe(true);
    expect(isHaEnabled('gcp', 'ZONAL')).toBe(false);
    expect(isHaEnabled('azure', 'ZoneRedundant')).toBe(true);
    expect(isHaEnabled('azure', 'None')).toBe(false);
  });

  it('does not treat another cloud\'s "on" value as on', () => {
    expect(isHaEnabled('aws', 'REGIONAL')).toBe(false);
    expect(isHaEnabled('gcp', 'Yes')).toBe(false);
  });
});
