/**
 * CSV export for the Events and Activity tables. Every cell is quoted when it holds a comma, a quote or a line break,
 * and a cell that starts with = + - @ (or a tab or carriage return) gets a leading apostrophe so a spreadsheet does
 * not run it as a formula.
 */
const FORMULA_START = /^[=+\-@\t\r]/;
export function csvCell(value: unknown): string {
  let text = value === null || value === undefined ? '' : String(value);
  if (FORMULA_START.test(text)) text = `'${text}`;
  return /[",\r\n]/.test(text) ? `"${text.replace(/"/g, '""')}"` : text;
}
export function toCsv(headers: string[], rows: Array<Array<unknown>>): string {
  return [headers, ...rows].map(r => r.map(csvCell).join(',')).join('\r\n');
}
/** Saves `text` as a file through the browser. Returns false where there is no DOM download (the caller can say so). */
export function downloadCsv(filename: string, text: string): boolean {
  if (typeof document === 'undefined' || typeof URL.createObjectURL !== 'function') return false;
  const url = URL.createObjectURL(new Blob([`\uFEFF${text}`], { type: 'text/csv;charset=utf-8' }));
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
  return true;
}
