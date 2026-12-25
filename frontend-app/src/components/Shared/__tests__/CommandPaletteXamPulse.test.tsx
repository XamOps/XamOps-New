/** The global command palette finds every page of the XamPulse sidebar area, SRE incidents included. */
import { afterEach, beforeAll, describe, expect, it } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { CommandPalette } from '../CommandPalette';
import { makeXamTabGate } from '../../../constants/xamopsTabs';
import { visibleXamPulseNav } from '../../../constants/xampulseNav';

beforeAll(() => {
  // cmdk measures and scrolls its list, which jsdom does not implement.
  globalThis.ResizeObserver ??= class { observe() {} unobserve() {} disconnect() {} } as unknown as typeof ResizeObserver;
  Element.prototype.scrollIntoView ??= () => {};
});
afterEach(cleanup);

const Where: React.FC = () => {
  const location = useLocation();
  return <p data-testid="where">{location.pathname}{location.search}</p>;
};

const open = () => {
  render(
    <MemoryRouter initialEntries={['/unified-dashboard']}>
      <CommandPalette />
      <Routes><Route path="*" element={<Where />} /></Routes>
    </MemoryRouter>,
  );
  fireEvent.keyDown(document, { key: 'k', ctrlKey: true });
};

const search = (term: string) => fireEvent.change(screen.getByPlaceholderText('Search pages, features...'), { target: { value: term } });

describe('Command palette and the XamPulse area', () => {
  it('lists a page for every sidebar item', () => {
    open();
    const paths = screen.getAllByRole('option').map((o) => o.textContent ?? '');
    const gate = makeXamTabGate(null);
    const hrefs = visibleXamPulseNav({ isModuleAllowed: gate.isModuleAllowed, isTabAllowed: gate.isTabAllowed, agentObservability: true })
      .flatMap((g) => g.items.map((i) => i.href));
    hrefs.forEach((href) => expect(paths.some((p) => p.endsWith(href)), href).toBe(true));
  });

  it.each([
    ['sre', '/sre'],
    ['respond incidents', '/sre'],
    ['services', '/xampulse/apm'],
    ['apm', '/xampulse/apm'],
    ['mission control', '/xampulse/overview'],
    ['infrastructure', '/xampulse/infrastructure'],
    ['silences', '/xampulse/alerts?view=silences'],
    ['agent observability', '/aiops/agent-observability'],
  ])('finds "%s" and opens %s', (term, path) => {
    open();
    search(term);
    const option = screen.getAllByRole('option').find((o) => o.textContent?.endsWith(path));
    expect(option, `${term} → ${path}`).toBeDefined();
    fireEvent.click(option!);
    expect(screen.getByTestId('where')).toHaveTextContent(path);
  });
});
