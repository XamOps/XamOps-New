import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import JenkinsServersTable from './JenkinsServersTable';

const renderTable = (
  connection: 'CONFIGURED' | 'SYNCED' | 'BLOCKED' | undefined,
  statusMessage?: string,
  jenkinsUrl = 'https://jenkins.example.com',
) =>
  render(
    <MemoryRouter>
      <JenkinsServersTable
        isLoading={false}
        onRemove={vi.fn()}
        jenkinsConfigs={[{
          id: 7,
          jenkinsUrl,
          username: 'svc',
          connectionStatus: connection,
          statusMessage,
        }]}
      />
    </MemoryRouter>,
  );

describe('JenkinsServersTable', () => {
  it('quarantines an unsafe saved connection instead of linking to it', () => {
    renderTable('BLOCKED', 'Jenkins URL points to a blocked internal or metadata address.');

    expect(screen.getByText('Blocked')).toBeInTheDocument();
    expect(screen.getByText('Outbound requests disabled')).toBeInTheDocument();
    expect(screen.getByText(/blocked internal or metadata/)).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: /Open Dashboard/i })).not.toBeInTheDocument();
  });

  it('quarantines an unsafe URL shape even with an older backend response', () => {
    renderTable(undefined, undefined, 'http://xamops-service:8081/actuator/env?x=');

    expect(screen.getByText('Blocked')).toBeInTheDocument();
    expect(screen.getByText(/unsupported format/)).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: /Open Dashboard/i })).not.toBeInTheDocument();
  });

  it('keeps the Jenkins dashboard link available for a healthy connection', () => {
    renderTable('SYNCED');

    expect(screen.getByText('Synced')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /Open Dashboard/i }))
      .toHaveAttribute('href', 'https://jenkins.example.com');
  });
});
