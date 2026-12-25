/**
 * Add account: a picker of what can be connected, then a guided flow per provider.
 *
 * The chosen provider lives in the URL (?provider=aws), so a link can open a flow directly (the
 * Accounts page sends "Run setup again" for Azure here) and the browser's Back button returns to the
 * picker. Changing it keeps the page mounted (inPageState).
 */
import React, { useCallback, useEffect, useState } from 'react';
import { Link, useLocation, useNavigate, useSearchParams } from 'react-router-dom';
import { useTopbarActions } from '../contexts/TopbarContext';
import { useAccountManager } from '../hooks/useAccountManager';
import { useAppIntegrations } from '../hooks/useAppIntegrations';
import { fetchOnboardingAccounts } from '../hooks/useUpwindOnboarding';
import { inPageState } from '../utils/inPageNavigation';
import {
  AwsFlow, AzureFlow, GcpFlow, GitHubFlow, JenkinsFlow, PICK_IDS, PICK_NAME, PICK_TAG, ProviderPicker, XamSecureSection,
  type PickId,
} from '../components/AddAccount';
import { BTN_SECONDARY, FONT_TITLE, INK, MUTED, ProviderTag } from '../components/Accounts/kit';

const LEAD: Record<PickId, string> = {
  aws: 'Four steps. XamOps lists the account as Pending once it creates the stack, and as Connected when the role works.',
  gcp: 'Four steps. Nothing is saved until you connect on the last one.',
  azure: 'Four steps. Nothing is saved until you connect on the last one.',
  github: 'Two steps. Nothing is saved until you connect.',
  jenkins: 'Two steps. Nothing is saved until you connect.',
  xamsecure: 'Turn on security monitoring for an AWS account that is already connected. Each account gets its own stack.',
};

const AddAccountPage: React.FC = () => {
  const navigate = useNavigate();
  const location = useLocation();
  const [searchParams] = useSearchParams();
  const { setActions, clearActions } = useTopbarActions();
  const { accounts, githubConfigs, jenkinsConfigs } = useAccountManager();
  const apps = useAppIntegrations();
  const [xamsecure, setXamsecure] = useState<{ protected: number; total: number } | null | 'error'>(null);
  /** Bumped by "Add another", so the next flow starts empty. */
  const [run, setRun] = useState(0);

  const requested = searchParams.get('provider') as PickId | null;
  const provider: PickId | null = requested && PICK_IDS.includes(requested) ? requested : null;

  const choose = useCallback((next: PickId | null) => {
    navigate({ search: next ? `?provider=${next}` : '' }, { state: inPageState(location) });
  }, [navigate, location]);

  useEffect(() => {
    let cancelled = false;
    fetchOnboardingAccounts()
      .then((rows) => {
        if (cancelled) return;
        const aws = rows.filter((a) => a.provider?.toUpperCase() === 'AWS');
        setXamsecure({ total: aws.length, protected: aws.filter((a) => a.status === 'CONNECTED').length });
      })
      .catch(() => { if (!cancelled) setXamsecure('error'); });
    return () => { cancelled = true; };
  }, []);

  // A new view starts at the top.
  useEffect(() => {
    document.getElementById('main-content')?.scrollTo({ top: 0 });
  }, [provider, run]);

  useEffect(() => {
    setActions(
      <div className="flex items-center gap-2">
        {provider && (
          <button type="button" onClick={() => choose(null)} className={`${BTN_SECONDARY} h-8 px-3 text-[12.5px]`}>
            Change provider
          </button>
        )}
        <Link to="/account-manager" className={`${BTN_SECONDARY} h-8 px-3 text-[12.5px]`}>Cancel</Link>
      </div>,
    );
    return () => clearActions();
  }, [provider, choose, setActions, clearActions]);

  const addAnother = useCallback(() => {
    setRun((n) => n + 1);
    choose(null);
  }, [choose]);

  const flow = () => {
    switch (provider) {
      case 'aws':
        return <AwsFlow key={run} existingAccounts={accounts} onAddAnother={addAnother} />;
      case 'gcp':
        return <GcpFlow key={run} existingAccounts={accounts} onAddAnother={addAnother} />;
      case 'azure':
        return (
          <AzureFlow
            key={run}
            existingAccounts={accounts}
            onAddAnother={addAnother}
            initialSubscriptionId={run === 0 ? searchParams.get('subscription') ?? '' : ''}
          />
        );
      case 'github':
        return <GitHubFlow key={run} existing={githubConfigs} onAddAnother={addAnother} />;
      case 'jenkins':
        return <JenkinsFlow key={run} existing={jenkinsConfigs} onAddAnother={addAnother} />;
      case 'xamsecure':
        return <div className="max-w-[900px]"><XamSecureSection embedded /></div>;
      default:
        return null;
    }
  };

  return (
    <div className="px-6 pb-12 pt-5">
      <div className="mx-auto max-w-[1360px]">
        {provider ? (
          <>
            <div className="mb-6 flex items-center gap-3">
              <ProviderTag tag={PICK_TAG[provider]} size="lg" />
              <div className="min-w-0">
                <h1 className={`m-0 text-[28px] font-semibold leading-[1.05] ${INK} ${FONT_TITLE}`}>
                  {provider === 'xamsecure' ? PICK_NAME.xamsecure : `Connect ${PICK_NAME[provider]}`}
                </h1>
                <p className={`m-0 mt-0.5 text-[13px] ${MUTED}`}>{LEAD[provider]}</p>
              </div>
            </div>
            {flow()}
          </>
        ) : (
          <ProviderPicker
            accounts={accounts}
            githubCount={githubConfigs.length}
            jenkinsCount={jenkinsConfigs.length}
            xamsecure={xamsecure}
            apps={apps}
            onPick={choose}
          />
        )}
      </div>
    </div>
  );
};

export default AddAccountPage;
