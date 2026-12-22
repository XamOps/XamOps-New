import { describe, it, expect } from 'vitest';
import { formatISTPrecise, formatUtcExact } from '../timeUtils';

describe('formatISTPrecise', () => {
  it('converts UTC to IST (+5:30)', () => {
    expect(formatISTPrecise('2026-12-21T07:38:00Z')).toBe('21 Dec 2026, 1:08:00 pm IST');
  });
  it('accepts microsecond ISO input', () => {
    expect(formatISTPrecise('2026-12-21T07:38:00.872671Z')).toBe('21 Dec 2026, 1:08:00 pm IST');
  });
  it('rolls the date over at the UTC/IST midnight boundary', () => {
    expect(formatISTPrecise('2026-12-21T18:29:59Z')).toBe('21 Dec 2026, 11:59:59 pm IST');
    expect(formatISTPrecise('2026-12-21T18:30:00Z')).toBe('22 Dec 2026, 12:00:00 am IST');
  });
  it('has no daylight saving shift', () => {
    expect(formatISTPrecise('2026-06-21T07:38:00Z')).toBe('21 Jun 2026, 1:08:00 pm IST');
  });
  it('returns an empty string for null, empty or invalid input', () => {
    expect(formatISTPrecise(null)).toBe('');
    expect(formatISTPrecise(undefined)).toBe('');
    expect(formatISTPrecise('')).toBe('');
    expect(formatISTPrecise('not a date')).toBe('');
  });
});

describe('formatUtcExact', () => {
  it('shows the exact UTC value to the second', () => {
    expect(formatUtcExact('2026-12-21T07:38:00.872671Z')).toBe('2026-12-21 07:38:00 UTC');
  });
  it('returns an empty string for null or invalid input', () => {
    expect(formatUtcExact(null)).toBe('');
    expect(formatUtcExact('nope')).toBe('');
  });
});
