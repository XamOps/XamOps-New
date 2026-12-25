import { describe, it, expect } from 'vitest';
import { csvCell, toCsv } from '../csv';
describe('csv', () => {
  it('quotes commas, quotes and line breaks', () => {
    expect(csvCell('a,b')).toBe('"a,b"');
    expect(csvCell('say "hi"')).toBe('"say ""hi"""');
    expect(csvCell('line\nbreak')).toBe('"line\nbreak"');
    expect(csvCell(null)).toBe('');
    expect(csvCell(undefined)).toBe('');
    expect(csvCell(3)).toBe('3');
  });
  it('stops a spreadsheet from running a cell as a formula', () => {
    for (const bad of ['=SUM(A1)', '+1', '-2', '@cmd', '\tx', '\rx']) {
      expect(csvCell(bad).replace(/^"/, '')).toMatch(/^'/);
    }
    expect(csvCell('=HYPERLINK("http://x")')).toBe('"\'=HYPERLINK(""http://x"")"');
    expect(csvCell('safe=1')).toBe('safe=1');
  });
  it('writes a header row and CRLF between rows', () => {
    expect(toCsv(['A', 'B'], [[1, 'x,y'], [2, '=1']])).toBe('A,B\r\n1,"x,y"\r\n2,\'=1');
  });
});
