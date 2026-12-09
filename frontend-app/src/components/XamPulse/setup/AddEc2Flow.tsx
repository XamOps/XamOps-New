import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { xampulseSetupApi } from '../../../api/xampulseSetupApi';
import { useInstanceCandidates, useSetupOverview } from '../../../hooks/xampulse/useXamPulseQueries';
import type {
  XpAddInstancesAction, XpInstanceCandidate, XpSetupOverview, XpSetupRegion, XpStackLink,
} from '../../../types/xampulse';
import PermissionGapNotice from '../../Shared/PermissionGapNotice';
import { Card, ErrorState, SkeletonBlock } from '../ui/ui';
import { INSTANCE_RE, REGION_RE } from './setupLogic';
import { StackTemplateNote } from './StackTemplateNote';
import { StackApply } from './StackApply';

interface AddEc2FlowProps {
  accountId: number;
  overview: XpSetupOverview;
  preselect?: string[];
  onClose: () => void;
}

const plural = (count: number, one: string, many = `${one}s`): string => count === 1 ? one : many;

type RegionBlock = { kind: 'PENDING' | 'DEPLOYING' | 'FAILED'; message: string };

function regionBlock(target: XpSetupRegion | undefined): RegionBlock | null {
  if (!target) return null;
  if (target.pendingTargetChange) {
    return { kind: 'PENDING', message: `A Manage existing target change is pending in ${target.region}. Apply it in AWS or restore the deployed target, then refresh Setup before adding EC2.` };
  }
  if (target.stackState === 'DEPLOYING') {
    return { kind: 'DEPLOYING', message: `The AWS stack in ${target.region} is deploying. Wait for it to finish and refresh Setup before adding EC2.` };
  }
  if (target.stackState === 'FAILED') {
    return { kind: 'FAILED', message: `The existing AWS stack in ${target.region} failed. Repair or delete that stack in AWS, then refresh Setup before adding EC2.` };
  }
  return null;
}

function eligibilityBlock(candidate: XpInstanceCandidate, target?: XpSetupRegion): string | null {
  if (candidate.inScope) return null;
  if (candidate.state.toLowerCase() !== 'running') {
    if (candidate.state.toLowerCase() === 'stopped') return 'Stopped. Start this instance before adding it.';
    return `Instance state is ${candidate.state || 'unknown'}. It must be running before it can be added.`;
  }
  if (candidate.ssmManaged === false) {
    return 'Not online in AWS Systems Manager. Bring the managed node online before adding it.';
  }
  if (candidate.ssmManaged === null) {
    return 'Systems Manager eligibility is unknown because the inventory lookup was incomplete. Check the recorded SSM permission gap and retry discovery.';
  }
  return regionBlock(target)?.message ?? null;
}

const isEligible = (candidate: XpInstanceCandidate, target?: XpSetupRegion): boolean =>
  !candidate.inScope && eligibilityBlock(candidate, target) === null;

const enrolled = (candidate: XpInstanceCandidate): boolean => candidate.agent.status === 'ACTIVE' || candidate.agent.status === 'STALE';

/** Listed by instance ID in this region's target: the whole explicit target, or next to a tag rule. */
const listedById = (candidate: XpInstanceCandidate, target?: XpSetupRegion): boolean =>
  target !== undefined && (target.targetMode === 'INSTANCES' || target.targetMode === 'TAG')
  && (target.targetInstanceIds ?? []).includes(candidate.instanceId);

/**
 * An instance already saved by instance ID whose agent never enrolled, most often because the AWS stack update from
 * an earlier add was not approved. Selecting it again returns the complete AWS approval link once more; the target
 * itself does not change.
 */
const canResend = (candidate: XpInstanceCandidate, target?: XpSetupRegion): boolean =>
  candidate.inScope && !enrolled(candidate) && target !== undefined && target.configured === true
  && listedById(candidate, target) && regionBlock(target) === null;

/** A tag-targeted region: an instance added there gets the tag, or is added by instance ID next to the tag rule. */
const tagRegion = (target?: XpSetupRegion): target is XpSetupRegion =>
  target !== undefined && target.configured === true && target.targetMode === 'TAG' && !!target.tagKey;

/** Why the review cannot describe (and so cannot confirm) an add into this region, or null when it can. */
function previewProblem(target: XpSetupRegion | undefined): string | null {
  if (!target) return null;
  if (target.configured === undefined) {
    return `Setup could not read the target rule for ${target.region} from the server, which may be running an older version than this page. Refresh Setup and try again.`;
  }
  if (target.targetMode === 'TAG' && !target.tagKey) {
    return `The tag rule in ${target.region} has no tag key, so there is no tag to add. Set the tag rule in Manage existing first.`;
  }
  return null;
}

function safeHttpsUrl(value: string | undefined): string | undefined {
  if (!value) return undefined;
  try {
    const parsed = new URL(value);
    return parsed.protocol === 'https:' ? parsed.toString() : undefined;
  } catch {
    return undefined;
  }
}

function cloudFormationConsoleUrl(region: string): string | undefined {
  if (!REGION_RE.test(region)) return undefined;
  return `https://${region}.console.aws.amazon.com/cloudformation/home?region=${encodeURIComponent(region)}#/stacks`;
}

function ec2ConsoleUrl(region: string, instanceId: string): string | undefined {
  if (!REGION_RE.test(region) || !INSTANCE_RE.test(instanceId)) return undefined;
  return `https://${region}.console.aws.amazon.com/ec2/home?region=${encodeURIComponent(region)}#InstanceDetails:instanceId=${encodeURIComponent(instanceId)}`;
}

const CopyButton: React.FC<{ label: string; value: string }> = ({ label, value }) => {
  const [copied, setCopied] = useState(false);
  const copy = () => {
    void navigator.clipboard?.writeText(value).then(() => {
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1500);
    }).catch(() => setCopied(false));
  };
  return <button type="button" className="xp-btn xp-btn--ghost xp-btn--sm" aria-label={label} onClick={copy}>{copied ? 'Copied' : 'Copy'}</button>;
};

/** The AWS console path: a new stack (quick-create), or the fallback for an update XamOps may not apply itself. */
const ManualStackApproval: React.FC<{ link: XpStackLink; region: string }> = ({ link, region }) => {
  const update = link.action === 'UPDATE';
  const url = safeHttpsUrl(update ? link.updateUrl : link.quickCreateUrl);
  const parameters = Object.entries(link.parameters ?? {});
  return (
    <div className="xp-banner" style={{ marginTop: 10 }}>
      <strong>{update ? 'Approve the stack update' : 'Approve the regional stack'} in AWS</strong>
      <p style={{ margin: '6px 0' }}>
        {update
          ? 'The existing target rule is preserved. AWS applies the additive target parameters shown below only after you approve the update.'
          : 'No live regional stack is available. Approve this stack before an agent can enroll from the selected instance.'}
      </p>
      {url
        ? <a className="xp-btn xp-btn--primary" href={url} target="_blank" rel="noopener noreferrer">Open AWS {update ? 'Update stack' : 'Create stack'} for {region}</a>
        : <p className="xp-err" role="alert">The backend did not return a valid HTTPS AWS approval link. Refresh and try again.</p>}
      {parameters.length > 0 && (
        <div className="xp-table-wrap" style={{ marginTop: 10 }}><table className="xp-table"><caption className="xp-sr">Stack parameters for {region}</caption>
          <thead><tr><th scope="col">Parameter</th><th scope="col">Full value</th></tr></thead>
          <tbody>{parameters.map(([key, value]) => <tr key={key}>
            <td className="xp-mono">{key}</td>
            <td className="xp-mono" style={{ wordBreak: 'break-all' }}>{value === '' ? '(empty)' : value} <CopyButton label={`Copy ${key}`} value={value} /></td>
          </tr>)}</tbody>
        </table></div>
      )}
      {update && <StackTemplateNote link={link} />}
      {update && <p className="xp-muted" style={{ marginBottom: 0 }}>Keep every AWS parameter not listed here unchanged, then submit the update.</p>}
    </div>
  );
};

/** An existing stack is updated from here in one click; a new one is created in AWS with every value filled in. */
const StackApproval: React.FC<{ accountId: number; link: XpStackLink; region: string; onApplied: () => void }> = ({ accountId, link, region, onApplied }) =>
  link.action === 'UPDATE'
    ? <StackApply accountId={accountId} link={link} onApplied={onApplied} manual={(l) => <ManualStackApproval link={l} region={region} />} />
    : <ManualStackApproval link={link} region={region} />;

const TagAction: React.FC<{ action: XpAddInstancesAction }> = ({ action }) => {
  const tag = `${action.tagKey ?? ''}=${action.tagValue ?? ''}`;
  return (
    <div className="xp-banner xp-banner--warn" style={{ marginTop: 10 }}>
      <strong>Add only this existing target tag in AWS</strong>
      <div className="xp-row" style={{ margin: '8px 0' }}>
        <code className="xp-mono">{tag}</code>
        <CopyButton label={`Copy target tag ${tag}`} value={tag} />
      </div>
      <p style={{ margin: '6px 0' }}>Add this key and value to each selected instance. Keep every other instance tag unchanged. The existing XamPulse tag target rule also remains unchanged.</p>
      <p className="xp-muted">XamOps does not write the tag and does not need additional EC2 tag-write permission.</p>
      <ul>
        {action.instanceIds.map((instanceId) => {
          const url = ec2ConsoleUrl(action.region, instanceId);
          return <li key={instanceId}>{url
            ? <a href={url} target="_blank" rel="noopener noreferrer" aria-label={`Open ${instanceId} in the EC2 console`}>{instanceId}</a>
            : <span className="xp-mono">{instanceId}</span>}</li>;
        })}
      </ul>
    </div>
  );
};

function PreviewRegion({ region, target, instanceIds, byId }: { region: string; target: XpSetupRegion | undefined; instanceIds: string[]; byId: string[] }) {
  const noStack = !target || target.stackState === 'NONE';
  const problem = previewProblem(target);
  const viaId = instanceIds.filter((id) => byId.includes(id));
  const viaTag = instanceIds.filter((id) => !byId.includes(id));
  return (
    <li className="xp-lane">
      <strong>{region}</strong> <span className="xp-muted">{instanceIds.join(', ')}</span>
      {problem ? (
        <p className="xp-err" role="alert" style={{ marginBottom: 0 }}>{problem}</p>
      ) : !target || target.configured === false ? (
        <p style={{ marginBottom: 0 }}>No target rule is configured for this region. The backend will create an explicit additive target, and you must approve the new regional AWS stack.</p>
      ) : target.targetMode === 'TAG' ? (
        <>
          <p style={{ marginBottom: 4 }}>Existing target rule: <code className="xp-mono">{target.tagKey}={target.tagValue || 'true'}</code>. It stays exactly as it is.</p>
          {viaTag.length > 0 && <p style={{ margin: '0 0 4px' }}><strong>By tag:</strong> {viaTag.join(', ')}. Only this tag is added to {viaTag.length === 1 ? 'this instance' : 'these instances'} in AWS; every other tag remains unchanged.</p>}
          {viaId.length > 0 && <p style={{ margin: '0 0 4px' }}><strong>By instance ID (no tag):</strong> {viaId.join(', ')}. {viaId.length === 1 ? 'It is' : 'They are'} added to the region’s ID list next to the tag rule, which needs one AWS stack update. Connected instances are not touched.</p>}
          {noStack && <p className="xp-err">No regional stack exists yet; stack creation approval is also required.</p>}
        </>
      ) : target.targetMode === 'ALL_MANAGED' ? (
        <p style={{ marginBottom: 0 }}>The existing all-managed rule remains unchanged.{noStack ? ' No regional stack exists yet, so AWS stack creation approval is required.' : ''}</p>
      ) : (
        <p style={{ marginBottom: 0 }}>The selected IDs are merged with every existing explicit ID. {noStack ? 'No regional stack exists yet, so AWS stack creation approval is required.' : 'Approve the returned AWS stack update to apply the full merged target set.'}</p>
      )}
    </li>
  );
}

export const AddEc2Flow: React.FC<AddEc2FlowProps> = ({ accountId, overview, preselect = [], onClose }) => {
  const candidates = useInstanceCandidates(accountId);
  const setup = useSetupOverview(accountId);
  const client = useQueryClient();
  const [selected, setSelected] = useState<string[]>([]);
  /** Instances in a tag region chosen to be added by instance ID instead of by the tag. */
  const [byId, setById] = useState<string[]>([]);
  const [initialised, setInitialised] = useState(false);
  const [reviewing, setReviewing] = useState(false);
  const [confirmedCandidates, setConfirmedCandidates] = useState<XpInstanceCandidate[] | null>(null);
  const [confirmedOverview, setConfirmedOverview] = useState<XpSetupOverview | null>(null);
  const [refreshError, setRefreshError] = useState(false);
  const [refreshing, setRefreshing] = useState(false);

  useEffect(() => {
    if (!candidates.data || initialised) return;
    const wanted = new Set(preselect);
    setSelected(candidates.data.items.filter((candidate) => wanted.has(candidate.instanceId)
      && isEligible(candidate, overview.regions.find((region) => region.region === candidate.region)))
      .map((candidate) => candidate.instanceId));
    setInitialised(true);
  }, [candidates.data, initialised, overview.regions, preselect]);

  const refreshStatus = useCallback(async () => {
    setRefreshing(true);
    setRefreshError(false);
    try {
      await client.invalidateQueries({ queryKey: ['xp'], refetchType: 'none' });
      const [setupResult, candidateResult] = await Promise.all([setup.refetch(), candidates.refetch()]);
      setConfirmedOverview(!setupResult.error && setupResult.data ? setupResult.data : null);
      setConfirmedCandidates(!candidateResult.error && candidateResult.data ? candidateResult.data.items : null);
      if (setupResult.error || candidateResult.error) setRefreshError(true);
    } catch {
      setConfirmedOverview(null);
      setConfirmedCandidates(null);
      setRefreshError(true);
    } finally {
      setRefreshing(false);
    }
  }, [candidates, client, setup]);

  const add = useMutation({
    mutationFn: ({ instanceIds, byInstanceId }: { instanceIds: string[]; byInstanceId: string[] }) => xampulseSetupApi.addInstances(accountId,
      byInstanceId.length > 0 ? { instanceIds, byInstanceId } : { instanceIds }),
    onSuccess: async () => { await refreshStatus(); },
  });

  const items = candidates.data?.items ?? [];
  const uniquePreselect = useMemo(() => Array.from(new Set(preselect)), [preselect]);
  const omitted = useMemo(() => uniquePreselect.flatMap((instanceId) => {
    const candidate = items.find((item) => item.instanceId === instanceId);
    if (!candidate) return [{ instanceId, reason: 'Not found in this account’s discovered EC2 inventory.' }];
    if (candidate.inScope) return [{ instanceId, reason: 'Already monitored; no reselection is needed.' }];
    const reason = eligibilityBlock(candidate, overview.regions.find((region) => region.region === candidate.region));
    return reason ? [{ instanceId, reason }] : [];
  }), [items, overview.regions, uniquePreselect]);

  const selectedCandidates = selected.map((id) => items.find((item) => item.instanceId === id)).filter((item): item is XpInstanceCandidate => item !== undefined);
  const selectedByRegion = useMemo(() => {
    const grouped = new Map<string, string[]>();
    selectedCandidates.forEach((candidate) => grouped.set(candidate.region, [...(grouped.get(candidate.region) ?? []), candidate.instanceId]));
    return grouped;
  }, [selectedCandidates]);
  const resendIds = selectedCandidates.filter((candidate) => candidate.inScope).map((candidate) => candidate.instanceId);
  const targetOf = (candidate: XpInstanceCandidate) => overview.regions.find((region) => region.region === candidate.region);
  // Sent by instance ID: chosen so in a tag region, or already listed by ID there (a resend).
  const sendById = selectedCandidates.filter((candidate) => tagRegion(targetOf(candidate))
    && (byId.includes(candidate.instanceId) || listedById(candidate, targetOf(candidate)))).map((candidate) => candidate.instanceId);
  const newCount = selected.length - resendIds.length;
  const reviewProblem = Array.from(selectedByRegion.keys())
    .some((region) => previewProblem(overview.regions.find((item) => item.region === region)) !== null);
  const blockedRegions = useMemo(() => overview.regions.flatMap((target) => {
    const blocked = regionBlock(target);
    return blocked ? [{ target, blocked }] : [];
  }), [overview.regions]);

  if (candidates.isLoading && !candidates.data) return <SkeletonBlock height={320} label="Finding EC2 instances to add" />;
  if (candidates.error) return <ErrorState error={candidates.error} onRetry={() => { void candidates.refetch(); }} />;

  if (add.data) {
    const result = add.data;
    const actionByInstance = new Map<string, XpAddInstancesAction>();
    result.actions.forEach((action) => action.instanceIds.forEach((id) => actionByInstance.set(id, action)));
    const confirmed = (id: string) => confirmedCandidates?.find((candidate) => candidate.instanceId === id);
    const statusFor = (id: string): string => {
      const candidate = confirmed(id);
      const action = actionByInstance.get(id);
      if (!confirmedCandidates) return 'Waiting for refreshed backend status; enrollment and reporting are not yet confirmed.';
      if (!candidate) return 'Not present in the refreshed inventory; enrollment and reporting are not confirmed.';
      if (candidate.inScope && candidate.agent.status === 'ACTIVE') return 'Enrolled and reporting (confirmed by the backend).';
      if (!candidate.inScope && action?.kind === 'APPLY_TAG_AND_APPROVE_STACK') return 'Pending the target tag and AWS stack approval.';
      if (!candidate.inScope && action?.kind === 'APPLY_TAG') return 'Pending the target tag in AWS.';
      if (action?.stackLink) return candidate.inScope
        ? 'In desired scope; AWS stack approval and agent confirmation are still pending.'
        : 'Pending AWS stack approval.';
      if (candidate.inScope) return 'In desired scope; waiting for agent enrollment and reporting.';
      return 'Not yet confirmed in monitoring scope.';
    };
    return (
      <div className="xp-grid">
        <Card title="EC2 add request saved" id="xp-add-result">
          <div className="xp-grid xp-grid--kpi">
            <div className="xp-lane"><strong>{result.retainedInScope}</strong><span className="xp-cell-sub">existing retained</span></div>
            <div className="xp-lane"><strong>{result.selectedNew}</strong><span className="xp-cell-sub">new selected</span></div>
            <div className="xp-lane"><strong>{result.inScopeAfterSave}</strong><span className="xp-cell-sub">target scope after required AWS actions</span></div>
          </div>
          {result.alreadyInScope > 0 && <p>{result.alreadyInScope} selected {plural(result.alreadyInScope, 'instance was', 'instances were')} already in scope. The backend kept the target once and created no duplicate enrollment.</p>}
          {confirmedOverview ? (
            <p className="xp-banner" role="status">Backend-confirmed now: <strong>{confirmedOverview.instances.inScope} desired in scope</strong>, <strong>{confirmedOverview.instances.enrolled} enrolled</strong>, and <strong>{confirmedOverview.instances.reporting} reporting</strong>.</p>
          ) : <p className="xp-muted">Current desired, enrolled, and reporting counts could not yet be refreshed.</p>}
          {refreshError && <p className="xp-err" role="alert">Status refresh was incomplete. The add response is saved, but no new enrollment or reporting claim is shown.</p>}
        </Card>

        {result.actions.map((action) => <Card key={`${action.region}-${action.kind}`} title={`${action.region} · action required`}>
          {(action.kind === 'APPLY_TAG' || action.kind === 'APPLY_TAG_AND_APPROVE_STACK') && <TagAction action={action} />}
          {(action.kind === 'APPROVE_STACK' || action.kind === 'APPLY_TAG_AND_APPROVE_STACK') && (action.stackLink
            ? <StackApproval accountId={accountId} link={action.stackLink} region={action.region} onApplied={() => { void refreshStatus(); }} />
            : <p className="xp-err" role="alert">AWS stack approval is required, but no approval link was returned. Refresh and retry the add request.</p>)}
        </Card>)}
        {result.actions.length === 0 && <Card><p style={{ margin: 0 }}>The backend returned no AWS action for this request. Refresh status to confirm the current desired scope and agent state.</p></Card>}

        <Card title="Selected instance status" id="xp-add-status">
          <ul style={{ margin: 0 }}>{selected.map((id) => <li key={id}><code className="xp-mono">{id}</code>: {statusFor(id)}</li>)}</ul>
          <p className="xp-muted" style={{ marginBottom: 0 }}>XamPulse labels an added instance enrolled and reporting only after refreshed backend data shows it in scope with an active agent.</p>
        </Card>
        <div className="xp-row">
          <button type="button" className="xp-btn" disabled={refreshing} onClick={() => { void refreshStatus(); }}>{refreshing ? 'Refreshing status' : 'Refresh status'}</button>
          <button type="button" className="xp-btn xp-btn--primary" onClick={onClose}>Done</button>
        </div>
      </div>
    );
  }

  if (reviewing) {
    return (
      <div className="xp-grid">
        <Card title="Review additive EC2 change" id="xp-add-review">
          <div className="xp-banner xp-banner--ok" role="status">
            <strong>{overview.instances.inScope} existing monitored {plural(overview.instances.inScope, 'instance remains', 'instances remain')} monitored. {newCount} new {plural(newCount, 'instance will', 'instances will')} be added.</strong>
          </div>
          {resendIds.length > 0 && <p>{resendIds.length} selected {plural(resendIds.length, 'instance is', 'instances are')} already in the target but never enrolled: the AWS approval link is issued again and the target does not change.</p>}
          <p>Nothing already monitored will be removed, retagged, unenrolled, or stopped. This operation does not replace a region’s complete target set.</p>
          <ul style={{ listStyle: 'none', margin: 0, padding: 0, display: 'grid', gap: 8 }}>
            {Array.from(selectedByRegion.entries()).map(([region, ids]) => <PreviewRegion key={region} region={region} instanceIds={ids} byId={sendById} target={overview.regions.find((item) => item.region === region)} />)}
          </ul>
          {add.error && <div style={{ marginTop: 10 }}><ErrorState error={add.error} compact title={newCount > 0 ? 'Could not add the instances.' : 'Could not get the AWS approval link.'} /></div>}
          <div className="xp-row" style={{ marginTop: 14 }}>
            <button type="button" className="xp-btn xp-btn--primary" disabled={add.isPending || reviewProblem} onClick={() => add.mutate({ instanceIds: selected, byInstanceId: sendById })}>{add.isPending ? 'Adding EC2 instances' : newCount > 0 ? `Confirm add ${newCount} ${plural(newCount, 'instance')}` : 'Get the AWS approval link again'}</button>
            <button type="button" className="xp-btn" disabled={add.isPending} onClick={() => setReviewing(false)}>Back</button>
            <button type="button" className="xp-btn xp-btn--ghost" disabled={add.isPending} onClick={onClose}>Cancel</button>
          </div>
        </Card>
      </div>
    );
  }

  return (
    <div className="xp-grid">
      <Card title="Add EC2 instances" id="xp-add-ec2">
        <p style={{ marginTop: 0 }}><strong>{overview.instances.inScope} existing monitored {plural(overview.instances.inScope, 'instance remains', 'instances remain')} monitored.</strong> They stay selected by the current target rules and do not need reselection here.</p>
        <p className="xp-muted">Only discovered instances that are running, online in AWS Systems Manager, and outside the current monitoring scope can be added.</p>
        {uniquePreselect.length > 0 && <div className="xp-banner" role="note" style={{ marginBottom: 10 }}>
          <strong>{selected.length} eligible {plural(selected.length, 'instance')} preselected from Infrastructure.</strong>
          {omitted.length > 0 && <ul>{omitted.map(({ instanceId, reason }) => <li key={instanceId}><code className="xp-mono">{instanceId}</code>: {reason}</li>)}</ul>}
        </div>}
        <PermissionGapNotice services={['ec2', 'ssm']} />
        {blockedRegions.map(({ target, blocked }) => {
          const stackUrl = blocked.kind === 'FAILED' ? cloudFormationConsoleUrl(target.region) : undefined;
          return <div key={`${target.region}-${blocked.kind}`} className="xp-banner xp-banner--warn" role="alert" style={{ marginTop: 10 }}>
            <strong>{blocked.kind === 'PENDING' ? 'Pending Manage change' : blocked.kind === 'DEPLOYING' ? 'Stack deployment in progress' : 'Existing stack needs repair'}</strong>
            <p style={{ margin: '6px 0' }}>{blocked.message}</p>
            {stackUrl && <a className="xp-btn" href={stackUrl} target="_blank" rel="noopener noreferrer">Open existing stack list for {target.region}</a>}
          </div>;
        })}
        <div className="xp-table-wrap" style={{ marginTop: 10 }}><table className="xp-table"><caption className="xp-sr">Discovered EC2 instances and add eligibility</caption>
          <thead><tr><th scope="col">Instance</th><th scope="col">Region</th><th scope="col">EC2 state</th><th scope="col">Monitoring</th></tr></thead>
          <tbody>{items.map((candidate) => {
            const target = overview.regions.find((region) => region.region === candidate.region);
            const eligible = isEligible(candidate, target);
            const resend = canResend(candidate, target);
            const blocked = eligibilityBlock(candidate, target);
            return <tr key={candidate.instanceId}>
              <td><span className="xp-cell-name">{candidate.name || candidate.instanceId}</span><span className="xp-cell-sub xp-mono">{candidate.instanceId}</span></td>
              <td>{candidate.region}</td>
              <td>{candidate.state}<span className="xp-cell-sub">{candidate.ssmManaged === true ? 'SSM online' : candidate.ssmManaged === false ? 'Not SSM online' : 'SSM status unknown'}</span></td>
              <td>{eligible || resend ? (<>
                <label className="xp-row"><input type="checkbox" aria-label={resend ? `Get the AWS approval link again for ${candidate.instanceId}` : `Add ${candidate.instanceId}`} checked={selected.includes(candidate.instanceId)} onChange={(event) => {
                  setSelected(event.target.checked ? [...selected, candidate.instanceId] : selected.filter((id) => id !== candidate.instanceId));
                  if (!event.target.checked) setById(byId.filter((id) => id !== candidate.instanceId));
                }} /> {resend ? 'In the target, agent not installed: get the AWS approval link again' : 'Add this instance'}</label>
                {eligible && tagRegion(target) && selected.includes(candidate.instanceId) && (
                  <fieldset className="xp-row" style={{ border: 0, padding: 0, margin: '4px 0 0', gap: 12 }}>
                    <legend className="xp-sr">How to add {candidate.instanceId}</legend>
                    <label className="xp-row"><input type="radio" name={`how-${candidate.instanceId}`} checked={!byId.includes(candidate.instanceId)} onChange={() => setById(byId.filter((id) => id !== candidate.instanceId))} /> Add the tag <code className="xp-mono">{target.tagKey}={target.tagValue || 'true'}</code></label>
                    <label className="xp-row"><input type="radio" name={`how-${candidate.instanceId}`} checked={byId.includes(candidate.instanceId)} onChange={() => setById([...byId, candidate.instanceId])} /> By instance ID (no tag)</label>
                  </fieldset>
                )}
              </>) : candidate.inScope ? <strong>{enrolled(candidate) ? 'Already monitored' : 'In the target, agent not reporting yet'}</strong> : <span className="xp-muted">{blocked}</span>}</td>
            </tr>;
          })}</tbody>
        </table></div>
        {items.length === 0 && <p className="xp-muted">No EC2 instances were discovered for this account.</p>}
        <div className="xp-row" style={{ marginTop: 14 }}>
          <button type="button" className="xp-btn xp-btn--primary" disabled={selected.length === 0} onClick={() => setReviewing(true)}>Review {selected.length} {plural(selected.length, 'addition')}</button>
          <button type="button" className="xp-btn" onClick={onClose}>Cancel</button>
        </div>
      </Card>
    </div>
  );
};
