import { render, screen } from '@testing-library/react';
import { describe, it, expect } from 'vitest';
import { SreRemediation } from '../SreRemediation';
const report = [
  'Probable cause: the deploy chg-1 at 10:02 preceded the error spike',
  'Confidence: MEDIUM',
  'Evidence:',
  '- 5xx at 12% on i-web-1 at 10:05',
  'Suggested remediation:',
  '- Consider rolling back checkout-api to v1.41: the deploy at 10:02 preceded the error spike',
  '- Watch the 5xx rate for 15 minutes after the rollback',
].join('\n');
describe('SreRemediation', () => {
  it('renders the suggestions as text with the view-only note', () => {
    const { container } = render(<SreRemediation report={report} />);
    expect(screen.getByText('Suggested remediation')).toBeTruthy();
    expect(screen.getByText('Suggestions only. XamAI does not run anything.')).toBeTruthy();
    const items = screen.getAllByRole('listitem').map((li) => li.textContent);
    expect(items).toEqual([
      'Consider rolling back checkout-api to v1.41: the deploy at 10:02 preceded the error spike',
      'Watch the 5xx rate for 15 minutes after the rollback',
    ]);
    expect(screen.queryByRole('button')).toBeNull();
    expect(container.querySelector('a, button, form')).toBeNull();
  });
  it('renders nothing without the section', () => {
    const { container } = render(<SreRemediation report={'Probable cause: x\nEvidence:\n- y'} />);
    expect(container.innerHTML).toBe('');
    expect(render(<SreRemediation report={null} />).container.innerHTML).toBe('');
  });
});
