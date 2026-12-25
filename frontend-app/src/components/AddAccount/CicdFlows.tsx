/**
 * Connect a GitHub repository or a Jenkins server: the connection details, then review and connect.
 * The backend tests the token when connecting.
 */
import React, { useState } from 'react';
import type { GitHubConfig, JenkinsConfig } from '../../types/accountManager';
import { connectGitHubRepo, connectJenkinsServer } from '../../api/accountOnboardingApi';
import { FlowFrame, FlowSuccess, StepForm } from './FlowFrame';
import { Banner, EditButton, ExternalIcon, KeyValueList, LINK, MUTED, TextField } from '../Accounts/kit';

const REVIEW = { title: 'Review and connect', hint: 'XamOps tests the token' };

/** Accepts "owner/repo" or a github.com URL pasted into the owner field. */
function splitRepo(value: string): { owner: string; repo: string } | null {
  const m = value.trim().match(/^(?:https?:\/\/github\.com\/)?([\w.-]+)\/([\w.-]+?)(?:\.git)?\/?$/i);
  return m ? { owner: m[1], repo: m[2] } : null;
}

const GITHUB_NAME = /^[\w.-]+$/;

export const GitHubFlow: React.FC<{ existing: GitHubConfig[]; onAddAnother: () => void }> = ({ existing, onAddAnother }) => {
  const [step, setStep] = useState(0);
  const [touched, setTouched] = useState(false);
  const [owner, setOwner] = useState('');
  const [repo, setRepo] = useState('');
  const [pat, setPat] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState<string | null>(null);
  const [done, setDone] = useState(false);

  const o = owner.trim();
  const r = repo.trim();
  const duplicate = existing.find((c) => c.owner.toLowerCase() === o.toLowerCase() && c.repo.toLowerCase() === r.toLowerCase());
  const errors = {
    owner: GITHUB_NAME.test(o) ? null : 'Enter the user or organisation that owns the repository.',
    repo: !GITHUB_NAME.test(r) ? 'Enter the repository name.' : duplicate ? 'This repository is already connected.' : null,
    pat: pat.trim() ? null : 'Paste a personal access token.',
  };
  const onOwnerChange = (value: string) => {
    const split = splitRepo(value);
    if (split) {
      setOwner(split.owner);
      setRepo(split.repo);
    } else setOwner(value);
  };

  if (done) {
    return (
      <FlowSuccess
        title={`${o}/${r} is connected`}
        message="XamOps can read its workflow runs. They appear in CI/CD Pipelines."
        summary={[
          { label: 'Type', value: 'GitHub Actions' },
          { label: 'Repository', value: `${o}/${r}`, mono: true },
        ]}
        onAddAnother={onAddAnother}
        accountsHref="/account-manager?tab=cicd"
      />
    );
  }

  return (
    <FlowFrame steps={[{ title: 'Repository', hint: 'Owner, name and token' }, REVIEW]} current={step}>
      {step === 0 ? (
        <StepForm
          key="repo"
          title="Repository"
          lead="Track GitHub Actions for one repository."
          submitLabel="Continue"
          onSubmit={() => {
            setTouched(true);
            if (!errors.owner && !errors.repo && !errors.pat) {
              setTouched(false);
              setStep(1);
            }
          }}
        >
          <TextField id="gh-owner" label="Owner" value={owner} onChange={onOwnerChange} placeholder="my-organisation" hint="User or organisation. Pasting owner/repo or the repository URL fills both fields." error={touched ? errors.owner : null} mono />
          <TextField id="gh-repo" label="Repository" value={repo} onChange={setRepo} placeholder="my-repository" error={touched || duplicate ? errors.repo : null} mono />
          <TextField
            id="gh-pat"
            label="Personal access token"
            type="password"
            value={pat}
            onChange={setPat}
            placeholder="github_pat_…"
            hint="Stored encrypted. XamOps never shows it again."
            error={touched ? errors.pat : null}
            mono
          />
          <Banner tone="neutral" title="Which token">
            <p>
              A fine-grained token with read access to Actions and commit statuses on this repository. A classic token needs
              the <span className="font-semibold text-[#111]">repo:status</span> scope, or <span className="font-semibold text-[#111]">repo</span> for a private repository.
            </p>
            <p>
              <a href="https://github.com/settings/personal-access-tokens/new" target="_blank" rel="noopener noreferrer" className={`${LINK} inline-flex items-center gap-1`}>
                Create a token on GitHub <ExternalIcon />
              </a>
            </p>
          </Banner>
        </StepForm>
      ) : (
        <StepForm
          key="review"
          title="Review and connect"
          lead="XamOps tests the token against the repository when you connect."
          submitLabel={submitting ? 'Connecting…' : 'Connect repository'}
          submitting={submitting}
          onBack={() => setStep(0)}
          onSubmit={async () => {
            setSubmitting(true);
            setSubmitError(null);
            const result = await connectGitHubRepo({ owner: o, repo: r, pat: pat.trim() });
            setSubmitting(false);
            if (result.ok) setDone(true);
            else setSubmitError(result.error ?? 'Could not connect the repository.');
          }}
        >
          <KeyValueList
            rows={[
              { label: 'Repository', value: `${o}/${r}`, mono: true, action: <EditButton what="repository" onClick={() => setStep(0)} /> },
              { label: 'Token', value: '••••••••', mono: true, action: <EditButton what="token" onClick={() => setStep(0)} /> },
            ]}
          />
          {submitError && <Banner tone="bad" live title="XamOps couldn’t connect the repository">{submitError}</Banner>}
        </StepForm>
      )}
    </FlowFrame>
  );
};

/** https://host[:port][/path], with no credentials, query or fragment: the shape the backend accepts. */
function jenkinsUrlProblem(value: string): string | null {
  let url: URL;
  try {
    url = new URL(value.trim());
  } catch {
    return 'Enter the server’s address, starting with https://.';
  }
  if (url.protocol !== 'https:' && url.protocol !== 'http:') return 'Use an https:// address.';
  if (url.username || url.password) return 'Leave the username and token out of the address.';
  if (url.search || url.hash) return 'Use the base address only, without ? or #.';
  return null;
}

export const JenkinsFlow: React.FC<{ existing: JenkinsConfig[]; onAddAnother: () => void }> = ({ existing, onAddAnother }) => {
  const [step, setStep] = useState(0);
  const [touched, setTouched] = useState(false);
  const [url, setUrl] = useState('');
  const [username, setUsername] = useState('');
  const [token, setToken] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState<string | null>(null);
  const [done, setDone] = useState(false);

  const address = url.trim().replace(/\/+$/, '');
  const duplicate = existing.find((c) => c.jenkinsUrl.replace(/\/+$/, '').toLowerCase() === address.toLowerCase());
  const errors = {
    url: jenkinsUrlProblem(address) ?? (duplicate ? 'This server is already connected.' : null),
    username: username.trim() ? null : 'Enter the Jenkins username.',
    token: token.trim() ? null : 'Paste the user’s API token.',
  };
  const plainHttp = !errors.url && address.startsWith('http://');

  if (done) {
    return (
      <FlowSuccess
        title="Jenkins is connected"
        message="XamOps can read build jobs from this server. They appear in CI/CD Pipelines."
        summary={[
          { label: 'Type', value: 'Jenkins server' },
          { label: 'Address', value: address, mono: true },
          { label: 'Username', value: username.trim(), mono: true },
        ]}
        onAddAnother={onAddAnother}
        accountsHref="/account-manager?tab=cicd"
      />
    );
  }

  return (
    <FlowFrame steps={[{ title: 'Server', hint: 'Address, user and token' }, REVIEW]} current={step}>
      {step === 0 ? (
        <StepForm
          key="server"
          title="Server"
          lead="Connect a Jenkins server that XamOps can reach over HTTPS."
          submitLabel="Continue"
          onSubmit={() => {
            setTouched(true);
            if (!errors.url && !errors.username && !errors.token) {
              setTouched(false);
              setStep(1);
            }
          }}
        >
          <TextField id="jk-url" label="Jenkins address" type="url" value={url} onChange={setUrl} placeholder="https://jenkins.example.com" hint="The base address only." error={touched || duplicate ? errors.url : null} mono />
          {plainHttp && (
            <Banner tone="warn" className="mb-4">Plain HTTP servers and private addresses need approval from a XamOps administrator before XamOps connects to them.</Banner>
          )}
          <TextField id="jk-user" label="Username" value={username} onChange={setUsername} placeholder="ci-reader" error={touched ? errors.username : null} mono />
          <TextField
            id="jk-token"
            label="API token"
            type="password"
            value={token}
            onChange={setToken}
            hint="In Jenkins: your profile, then Configure, then API Token. Stored encrypted."
            error={touched ? errors.token : null}
            mono
          />
        </StepForm>
      ) : (
        <StepForm
          key="review"
          title="Review and connect"
          lead="XamOps signs in with the token when you connect."
          submitLabel={submitting ? 'Connecting…' : 'Connect server'}
          submitting={submitting}
          onBack={() => setStep(0)}
          onSubmit={async () => {
            setSubmitting(true);
            setSubmitError(null);
            const result = await connectJenkinsServer({ jenkinsUrl: address, username: username.trim(), apiToken: token });
            setSubmitting(false);
            if (result.ok) setDone(true);
            else setSubmitError(result.error ?? 'Could not connect to Jenkins.');
          }}
        >
          <KeyValueList
            rows={[
              { label: 'Address', value: address, mono: true, action: <EditButton what="address" onClick={() => setStep(0)} /> },
              { label: 'Username', value: username.trim(), mono: true, action: <EditButton what="username" onClick={() => setStep(0)} /> },
              { label: 'API token', value: '••••••••', mono: true, action: <EditButton what="token" onClick={() => setStep(0)} /> },
            ]}
          />
          {submitError && <Banner tone="bad" live title="XamOps couldn’t connect to Jenkins">{submitError}</Banner>}
          <p className={`mb-0 mt-3 text-[12.5px] ${MUTED}`}>Builds appear in CI/CD Pipelines after the first sync.</p>
        </StepForm>
      )}
    </FlowFrame>
  );
};
