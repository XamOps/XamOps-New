import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import UpdateStackBanner from '../UpdateStackBanner';
import type { StackCapabilities } from '../../../../api/autospottingApi';

const old: StackCapabilities = {
  applicable: true,
  templateVersion: 'rw-2026.10.1',
  latestVersion: 'rw-2026.11.1',
  updateRequired: true,
  missing: [{ code: 'AS_EVENTS_MULTI_REGION', label: 'events from every region', requiredForConversion: true }],
};

describe('UpdateStackBanner', () => {
  it('names the missing capability and the version it moves to', () => {
    render(<UpdateStackBanner capabilities={old} onUpdate={() => {}} consoleHref="/account-manager" />);
    expect(screen.getByRole('status', { name: 'Update stack' })).toHaveTextContent('events from every region');
    expect(screen.getByRole('status')).toHaveTextContent('rw-2026.10.1');
    expect(screen.getByRole('status')).toHaveTextContent('rw-2026.11.1');
  });

  it('says "to convert groups" only when a missing capability is needed to convert', () => {
    render(<UpdateStackBanner capabilities={old} onUpdate={() => {}} consoleHref="/x" />);
    expect(screen.getByRole('status')).toHaveTextContent('to convert groups');
  });
  it('does not say groups cannot convert when only a non-conversion capability is missing (23b Low 6)', () => {
    const lookupOnly: StackCapabilities = {
      ...old,
      templateVersion: 'rw-2026.11.1',
      latestVersion: 'rw-2026.11.2',
      missing: [{ code: 'AS_EVENTS_TAG_LOOKUP', label: 'event lookup of terminated instances', requiredForConversion: false }],
    };
    render(<UpdateStackBanner capabilities={lookupOnly} onUpdate={() => {}} consoleHref="/x" />);
    const text = screen.getByRole('status').textContent ?? '';
    expect(text).toContain('event lookup of terminated instances');
    expect(text).not.toContain('to convert groups');
    expect(text).toContain('Converting groups');
  });
  it('offers the change set path and the console path', () => {
    const onUpdate = vi.fn();
    render(<UpdateStackBanner capabilities={old} onUpdate={onUpdate} consoleHref="/account-manager" />);
    fireEvent.click(screen.getByRole('button', { name: 'Update stack' }));
    expect(onUpdate).toHaveBeenCalledOnce();
    expect(screen.getByRole('link', { name: 'Update in the AWS console' })).toHaveAttribute('href', '/account-manager');
  });

  it('says the version is not recorded when the account has none', () => {
    render(<UpdateStackBanner capabilities={{ ...old, templateVersion: null }} onUpdate={() => {}} consoleHref="/x" />);
    expect(screen.getByRole('status')).toHaveTextContent('not recorded');
  });

  it('renders nothing for a current stack, a read-only connection or no data', () => {
    const { container, rerender } = render(
      <UpdateStackBanner capabilities={{ ...old, updateRequired: false, missing: [] }} onUpdate={() => {}} consoleHref="/x" />,
    );
    expect(container).toBeEmptyDOMElement();
    rerender(<UpdateStackBanner capabilities={{ ...old, applicable: false }} onUpdate={() => {}} consoleHref="/x" />);
    expect(container).toBeEmptyDOMElement();
    rerender(<UpdateStackBanner capabilities={undefined} onUpdate={() => {}} consoleHref="/x" />);
    expect(container).toBeEmptyDOMElement();
  });
  it('says it is checking, and does not say to update, when the version is not recorded and the stack was not read (D-23d-03)', () => {
    render(
      <UpdateStackBanner
        capabilities={{ ...old, templateVersion: null, updateRequired: false, missing: [], versionStatus: 'UNVERIFIED' }}
        onUpdate={() => {}}
        consoleHref="/x"
      />,
    );
    const text = screen.getByRole('status', { name: 'Checking stack version' }).textContent ?? '';
    expect(text).toContain('not recorded');
    expect(text).toContain('checking');
    expect(screen.queryByRole('button', { name: 'Update stack' })).toBeNull();
  });
});
describe('UpdateStackBanner for stateful data preservation (PD-48)', () => {
  const stateful: StackCapabilities = {
    applicable: true,
    templateVersion: 'rw-2026.11.2',
    latestVersion: 'rw-2026.12.1',
    updateRequired: true,
    missing: [{ code: 'AS_STATEFUL_HANDOFF', label: 'stateful data preservation', requiredForConversion: false }],
  };
  it('offers the optional capability without saying that conversion is held back', () => {
    render(<UpdateStackBanner capabilities={stateful} onUpdate={() => {}} consoleHref="/x" />);
    const text = screen.getByRole('status', { name: 'Update stack' }).textContent ?? '';
    expect(text).toContain('stateful data preservation');
    expect(text).toContain('rw-2026.12.1');
    expect(text).not.toContain('to convert groups');
  });
  it('shows nothing for an account without a stateful group that is on rw-2026.11.2 (the backend lists nothing new)', () => {
    const none: StackCapabilities = { ...stateful, latestVersion: 'rw-2026.11.2', updateRequired: false, missing: [] };
    const { container } = render(<UpdateStackBanner capabilities={none} onUpdate={() => {}} consoleHref="/x" />);
    expect(container).toBeEmptyDOMElement();
  });
});
