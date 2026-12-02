import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';

// apiClient is answered by hand so the test controls the order responses arrive in.
const pending = new Map<string, Array<{ resolve: (v: unknown) => void; reject: (e: unknown) => void }>>();
vi.mock('../../utils/apiClient', () => ({
  default: {
    get: vi.fn((url: string) => new Promise((resolve, reject) => {
      const list = pending.get(url) ?? [];
      list.push({ resolve, reject });
      pending.set(url, list);
    })),
    post: vi.fn(),
    delete: vi.fn(),
  },
}));

import { useSonarQube } from '../useSonarQube';

const answer = async (url: string, value: unknown, index = 0) => {
  await waitFor(() => expect(pending.get(url)?.[index]).toBeDefined());
  await act(async () => pending.get(url)![index].resolve(value));
};
const fail = async (url: string, error: Error) => {
  await waitFor(() => expect(pending.get(url)?.[0]).toBeDefined());
  await act(async () => pending.get(url)![0].reject(error));
};

const PROJECTS = '/api/xamops/sonarqube/projects';
const metricsUrl = (id: number) => `/api/xamops/sonarqube/projects/${id}/metrics`;
const projects = [
  { id: 1, projectName: 'A', projectKey: 'a', serverUrl: 'https://s', token: '' },
  { id: 2, projectName: 'B', projectKey: 'b', serverUrl: 'https://s', token: '' },
];

describe('useSonarQube', () => {
  beforeEach(() => {
    pending.clear();
    sessionStorage.clear();
  });

  it('stays loading until the auto-selected project\'s metrics arrive', async () => {
    const { result } = renderHook(() => useSonarQube());
    await answer(PROJECTS, projects);
    // The project list is in, but its metrics are not: still loading, not a blank page.
    expect(result.current.isLoading).toBe(true);
    await answer(metricsUrl(1), { bugs: 3 });
    expect(result.current.isLoading).toBe(false);
    expect(result.current.metrics).toEqual({ bugs: 3 });
  });

  it('ignores a late answer for a project you switched away from', async () => {
    const { result } = renderHook(() => useSonarQube());
    await answer(PROJECTS, projects);
    act(() => result.current.setSelectedProjectId('2'));
    await answer(metricsUrl(2), { bugs: 20 });
    // Project 1's request was still in flight; its answer must not replace project 2's metrics.
    await answer(metricsUrl(1), { bugs: 1 });
    expect(result.current.selectedProjectId).toBe('2');
    expect(result.current.metrics).toEqual({ bugs: 20 });
  });

  it('flags a failed project list so the page does not say "No Projects Found"', async () => {
    const { result } = renderHook(() => useSonarQube());
    await fail(PROJECTS, new Error('HTTP 500: '));
    expect(result.current.projectsFailed).toBe(true);
    expect(result.current.error).toBe('The SonarQube project list could not be loaded.');
  });

  it('explains a 503 from SonarQube instead of showing a bare status', async () => {
    const { result } = renderHook(() => useSonarQube());
    await answer(PROJECTS, projects);
    await fail(metricsUrl(1), new Error('HTTP 503: '));
    expect(result.current.error).toMatch(/SonarQube did not return metrics/);
    expect(result.current.projectsFailed).toBe(false);
  });
});
