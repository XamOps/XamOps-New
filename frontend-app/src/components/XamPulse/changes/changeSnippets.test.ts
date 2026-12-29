import { describe, expect, it } from 'vitest';
import { SNIPPET_KINDS, curlExample, ingestUrl, snippet } from './changeSnippets';

const URL = ingestUrl('https://xamops.example.com');

const SECRET_REFS: Record<string, string[]> = {
  github: ['${{ secrets.XAMOPS_CHANGE_TOKEN }}'],
  gitlab: ['$XAMOPS_CHANGE_TOKEN', 'masked CI/CD variable'],
  jenkins: ["withCredentials([string(credentialsId: 'xamops-change-token', variable: 'XAMOPS_CHANGE_TOKEN')])"],
  argocd: ['$xamops-change-token', 'argocd-notifications-secret', 'trigger.on-deployed'],
};

const VARIABLES: Record<string, string[]> = {
  github: ['GITHUB_SHA', 'GITHUB_REPOSITORY', 'GITHUB_RUN_ID'],
  gitlab: ['CI_COMMIT_SHA', 'CI_PROJECT_PATH', 'CI_PIPELINE_URL'],
  jenkins: ['GIT_COMMIT', 'BUILD_URL'],
  argocd: ['.app.metadata.name', '.app.status.sync.revision'],
};

describe('change snippets', () => {
  it('builds the ingest URL from the origin', () => {
    expect(URL).toBe('https://xamops.example.com/api/v1/agent/xampulse/changes');
    expect(ingestUrl('https://xamops.example.com/')).toBe(URL);
  });

  it.each(SNIPPET_KINDS.map(([kind]) => kind))('%s sends to the URL with the token from a secret, never inlined', (kind) => {
    const text = snippet(kind, URL);
    expect(text).toContain(URL);
    expect(text).toContain('Authorization: Bearer');
    for (const ref of SECRET_REFS[kind]) expect(text).toContain(ref);
    for (const v of VARIABLES[kind]) expect(text).toContain(v);
    for (const field of ['"title"', '"service"', '"environment"', '"version"', '"commitSha"', '"url"']) expect(text).toContain(field);
    expect(text).not.toContain('xpc_');
  });

  it('the curl example reads the token from an environment variable', () => {
    const text = curlExample(URL);
    expect(text).toContain('Authorization: Bearer $XAMOPS_CHANGE_TOKEN');
    expect(text).not.toContain('xpc_');
  });
});
