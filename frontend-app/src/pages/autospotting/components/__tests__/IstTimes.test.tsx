import { describe, it, expect, vi, afterEach } from 'vitest';
import { render, screen } from '@testing-library/react';
import { EntryLine } from '../TimelineTab';
import { mergeTimeline } from '../timeline';
import { installFetch, renderWithProviders } from '../../__tests__/helpers';
import ActivityView from '../../views/ActivityView';
import type { GroupDetail } from '../../../../api/autospottingApi';

afterEach(() => vi.unstubAllGlobals());

describe('AutoSpotting times in IST', () => {
  it('Timeline shows IST with the exact UTC in the tooltip', () => {
    const detail = {
      transitions: [{ occurredAt: '2026-12-21T07:38:00.872671Z', fromState: 'A', toState: 'B', reasonCode: null, actorType: 'SYSTEM', operationId: null }],
    } as unknown as GroupDetail;
    const [entry] = mergeTimeline(detail, []);
    render(<EntryLine e={entry} showCodes={false} />);
    const el = screen.getByText('21 Dec 2026, 1:08:00 pm IST');
    expect(el).toHaveAttribute('title', '2026-12-21 07:38:00 UTC');
    expect(screen.queryByText(/872671/)).not.toBeInTheDocument();
  });
  it('Activity shows IST with the exact UTC in the tooltip', async () => {
    installFetch([
      {
        match: /\/accounts\/7\/audit/,
        responses: [{ body: [{
          id: 1, occurredAt: '2026-12-21T09:50:12Z', eventType: 'DRY_RUN', actorType: 'USER', actorRole: 'ROLE_USER',
          operationId: null, planId: null, groupId: null, groupKey: 'us-east-1/web-asg', action: 'ENABLE', outcome: 'OK', errorCode: null,
        }] }],
      },
    ]);
    renderWithProviders(<ActivityView accountId={7} />);
    const el = await screen.findByText('21 Dec 2026, 3:20:12 pm IST');
    expect(el).toHaveAttribute('title', '2026-12-21 09:50:12 UTC');
  });
});
