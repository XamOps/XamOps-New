import React, { useMemo, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { xampulseSetupApi } from '../../../api/xampulseSetupApi';
import { useInstanceCandidates } from '../../../hooks/xampulse/useXamPulseQueries';
import type { XpInstanceCandidate, XpRegionPlanRequest, XpSetupOverview, XpSetupRegion, XpStackLink, XpTargetMode } from '../../../types/xampulse';
import { Card, ErrorState, SkeletonBlock, friendlyError } from '../ui/ui';
import { INSTANCE_RE, MAX_INSTANCES_PER_REGION, REGION_RE } from './setupLogic';
import { StackTemplateNote } from './StackTemplateNote';
import { StackApply } from './StackApply';

interface ManageExistingEc2Props {
  accountId: number;
  overview: XpSetupOverview;
  onClose: () => void;
}

interface TargetDraft {
  mode: XpTargetMode;
  ids: string[];
  tagKey: string;
  tagValue: string;
  /** Instances added by instance id next to the tag rule. */
  tagIds: string[];
  confirmAll: boolean;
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

/** The AWS console path for the new rule: a new regional stack, or the fallback when XamOps may not apply an update. */
const ManualStackResult: React.FC<{ link: XpStackLink }> = ({ link }) => {
  const update = link.action === 'UPDATE';
  const url = safeHttpsUrl(update ? link.updateUrl : link.quickCreateUrl);
  const parameters = Object.entries(link.parameters ?? {});
  return (
    <div style={{ marginTop: 10 }}>
      <p>The saved target rule does not reach AWS until you approve this {update ? 'stack update' : 'new regional stack'}.</p>
      {url
        ? <a className="xp-btn xp-btn--primary" href={url} target="_blank" rel="noopener noreferrer">Open AWS {update ? 'Update stack' : 'Create stack'} for {link.region}</a>
        : <p className="xp-err" role="alert">The backend did not return a valid HTTPS AWS approval link. Refresh Setup before retrying.</p>}
      {parameters.length > 0 && <div className="xp-table-wrap" style={{ marginTop: 10 }}><table className="xp-table"><caption className="xp-sr">Replacement stack parameters</caption>
        <thead><tr><th scope="col">Parameter</th><th scope="col">New value</th></tr></thead>
        <tbody>{parameters.map(([key, value]) => <tr key={key}><td className="xp-mono">{key}</td><td className="xp-mono" style={{ wordBreak: 'break-all' }}>{value === '' ? '(clear)' : value}</td></tr>)}</tbody>
      </table></div>}
      {update && <StackTemplateNote link={link} />}
      {update && <p className="xp-muted">Keep every AWS parameter not listed above unchanged, then submit the update.</p>}
    </div>
  );
};

const StackResult: React.FC<{ accountId: number; link: XpStackLink; onApplied: () => void }> = ({ accountId, link, onApplied }) => (
  <Card title={link.action === 'UPDATE' ? 'Apply the new target in AWS' : 'Approve the replacement in AWS'} id="xp-manage-result">
    {link.action === 'UPDATE'
      ? <StackApply accountId={accountId} link={link} onApplied={onApplied} manual={(l) => <ManualStackResult link={l} />} />
      : <ManualStackResult link={link} />}
  </Card>
);

function persistedIds(region: XpSetupRegion, candidates: XpInstanceCandidate[]): string[] {
  if (region.targetMode === 'INSTANCES' && region.targetInstanceIds) return [...region.targetInstanceIds];
  // A tag or all-managed rule switched to picked instances starts from everything it covers now (tagged or listed);
  // an older setup response without the explicit list does the same.
  return candidates.filter((candidate) => candidate.region === region.region && candidate.inScope).map((candidate) => candidate.instanceId);
}

function ruleLabel(mode: XpTargetMode, ids: string[], tagKey: string, tagValue: string, tagIds: string[] = []): string {
  if (mode === 'TAG') return `Tag ${tagKey}=${tagValue || 'true'}${tagIds.length ? `, plus ${tagIds.length} by instance ID: ${tagIds.join(', ')}` : ''}`;
  if (mode === 'ALL_MANAGED') return 'Every SSM-managed instance in the region';
  return `Explicit instances (${ids.length}): ${ids.join(', ') || 'none'}`;
}

const sameIds = (left: string[], right: string[]): boolean => left.length === right.length && left.every((id, index) => id === right[index]);

const RegionEditor: React.FC<{
  accountId: number;
  region: XpSetupRegion;
  candidates: XpInstanceCandidate[];
  onClose: () => void;
}> = ({ accountId, region, candidates, onClose }) => {
  const originalIds = useMemo(() => persistedIds(region, candidates), [candidates, region]);
  const originalTagIds = useMemo(() => (region.targetMode === 'TAG' ? [...(region.targetInstanceIds ?? [])] : []), [region]);
  const [draft, setDraft] = useState<TargetDraft>({
    mode: region.targetMode,
    ids: originalIds,
    tagKey: region.tagKey ?? '',
    tagValue: region.tagValue ?? '',
    tagIds: originalTagIds,
    confirmAll: false,
  });
  const [confirming, setConfirming] = useState(false);
  const client = useQueryClient();
  const inRegion = candidates.filter((candidate) => candidate.region === region.region);
  const discovered = new Set(inRegion.map((candidate) => candidate.instanceId));
  const undiscoveredIds = draft.ids.filter((id) => !discovered.has(id));
  const oldTagKey = region.tagKey ?? '';
  const oldTagValue = region.tagValue ?? '';
  const removedIds = originalIds.filter((id) => !draft.ids.includes(id));
  const addedIds = draft.ids.filter((id) => !originalIds.includes(id));
  const changed = draft.mode !== region.targetMode
    || (draft.mode === 'INSTANCES' && region.targetMode === 'INSTANCES' && !sameIds(originalIds, draft.ids))
    || (draft.mode === 'TAG' && region.targetMode === 'TAG' && (draft.tagKey.trim() !== oldTagKey || draft.tagValue.trim() !== oldTagValue
      || !sameIds(originalTagIds, draft.tagIds)));
  const pending = region.pendingTargetChange === true;
  const canCreateStack = region.stackState === 'NONE';
  const targetValidation = draft.mode === 'INSTANCES'
    ? draft.ids.length === 0 ? 'Select at least one instance, or choose tag or all-managed targeting.'
      : draft.ids.length > MAX_INSTANCES_PER_REGION ? `No more than ${MAX_INSTANCES_PER_REGION} explicit instances are allowed.`
        : draft.ids.some((id) => !INSTANCE_RE.test(id)) ? 'One or more configured instance IDs are invalid.' : null
    : draft.mode === 'TAG' ? (!draft.tagKey.trim() ? 'Enter the existing or replacement tag key.' : null)
      : (!draft.confirmAll ? 'Confirm that every SSM-managed instance, including future instances, may be monitored.' : null);
  const validation = !region.targetRevision ? 'Refresh Setup before managing this target; its concurrency token is unavailable.'
    : region.stackState === 'DEPLOYING' ? 'Wait for the AWS stack deployment to finish, then refresh Setup before replacing this target.'
      : region.stackState === 'FAILED' ? 'Repair or delete the existing failed AWS stack, then refresh Setup before replacing this target.'
        : pending && changed ? 'Apply the pending Manage change in AWS or restore the deployed target before drafting another replacement.'
          : targetValidation;

  const request = (): XpRegionPlanRequest => draft.mode === 'INSTANCES'
    ? { targetMode: 'INSTANCES', instanceIds: draft.ids, expectedTargetRevision: region.targetRevision }
    : draft.mode === 'TAG'
      ? { targetMode: 'TAG', tagKey: draft.tagKey.trim(), tagValue: draft.tagValue.trim(), ...(draft.tagIds.length > 0 ? { instanceIds: draft.tagIds } : {}), expectedTargetRevision: region.targetRevision }
      : { targetMode: 'ALL_MANAGED', confirmAllManaged: true, expectedTargetRevision: region.targetRevision };

  const save = useMutation({
    mutationFn: () => xampulseSetupApi.regionPlan(accountId, region.region, request()),
    onSuccess: async () => { await client.invalidateQueries({ queryKey: ['xp'] }); },
  });
  // Discarding a pending replacement is asked once, in place, before it is sent.
  const [confirmRestore, setConfirmRestore] = useState(false);
  const restore = useMutation({
    mutationFn: () => xampulseSetupApi.restoreTarget(accountId, region.region, region.targetRevision ?? ''),
    onSuccess: async () => { await client.invalidateQueries({ queryKey: ['xp'] }); },
  });

  const update = (patch: Partial<TargetDraft>) => {
    setDraft((current) => ({ ...current, ...patch }));
    setConfirming(false);
  };

  if (save.data) return <><StackResult accountId={accountId} link={save.data} onApplied={() => { void client.invalidateQueries({ queryKey: ['xp'] }); }} /><button type="button" className="xp-btn" onClick={onClose}>Done</button></>;
  if (restore.data) {
    const r = restore.data;
    const ids = r.instanceIds ?? [];
    const rule = r.targetMode === 'TAG' ? ruleLabel('TAG', [], r.tagKey ?? '', r.tagValue ?? '', ids) : ruleLabel(r.targetMode, ids, '', '');
    return (
      <div className="xp-grid">
        <Card title={`Deployed target restored · ${r.region}`} id="xp-manage-restored">
          <p style={{ marginTop: 0 }}><strong>{rule}</strong></p>
          <p className="xp-muted" style={{ marginBottom: 0 }}>The pending replacement was discarded and nothing changed in AWS. Servers this rule covers get the agent at their next install run, within 30 minutes.</p>
        </Card>
        <div><button type="button" className="xp-btn" onClick={onClose}>Done</button></div>
      </div>
    );
  }

  const oldRule = ruleLabel(region.targetMode, originalIds, oldTagKey, oldTagValue, originalTagIds);
  const newRule = ruleLabel(draft.mode, draft.ids, draft.tagKey.trim(), draft.tagValue.trim(), draft.tagIds);
  const removedTagIds = originalTagIds.filter((id) => !draft.tagIds.includes(id));
  const nameOf = (id: string) => inRegion.find((candidate) => candidate.instanceId === id)?.name;

  return (
    <div className="xp-grid">
      <Card title={`Current target · ${region.region}`} id="xp-manage-current">
        <p style={{ marginTop: 0 }}><strong>{oldRule}</strong></p>
        <p className="xp-muted" style={{ marginBottom: 0 }}>Stack state: {region.stackState.toLowerCase()}. This Manage action replaces the complete target rule for this region.</p>
        {pending && <div className="xp-banner xp-banner--warn" role="alert" style={{ marginTop: 10 }}><strong>A replacement is pending.</strong> It already decides which servers keep the agent: a server outside it is told not to run one, even while the AWS stack still targets it. Apply this target in AWS or restore the deployed target before using Add EC2 or drafting another replacement. You can review the unchanged rule below to reopen its AWS approval link.</div>}
        {pending && (
          <div className="xp-row" style={{ gap: 8, marginTop: 10, flexWrap: 'wrap' }}>
            {confirmRestore ? <>
              <span>Discard this replacement and use the target the AWS stack runs now? Nothing changes in AWS.</span>
              <button type="button" className="xp-btn xp-btn--sm xp-btn--primary" disabled={restore.isPending || !region.targetRevision} onClick={() => restore.mutate()}>
                {restore.isPending ? 'Restoring…' : `Restore deployed target in ${region.region}`}
              </button>
              <button type="button" className="xp-btn xp-btn--sm" disabled={restore.isPending} onClick={() => setConfirmRestore(false)}>Keep the replacement</button>
            </> : <button type="button" className="xp-btn xp-btn--sm" onClick={() => setConfirmRestore(true)}>Restore deployed target</button>}
          </div>
        )}
        {restore.error && <p className="xp-err" role="alert">{friendlyError(restore.error)}</p>}
        {region.stackState === 'DEPLOYING' && <p className="xp-err" role="alert">Wait for the current AWS deployment to finish, then refresh Setup.</p>}
        {region.stackState === 'FAILED' && <p className="xp-err" role="alert">Repair or delete the existing failed stack in AWS before replacing its target. {cloudFormationConsoleUrl(region.region) && <a href={cloudFormationConsoleUrl(region.region)} target="_blank" rel="noopener noreferrer">Open the existing stack list.</a>}</p>}
      </Card>

      <Card title="Replacement target" id="xp-manage-draft">
        <div className="xp-seg" role="group" aria-label={`Replacement targeting for ${region.region}`} style={{ marginBottom: 10 }}>
          <button type="button" aria-pressed={draft.mode === 'INSTANCES'} onClick={() => update({ mode: 'INSTANCES' })}>Pick instances</button>
          <button type="button" aria-pressed={draft.mode === 'TAG'} onClick={() => update({ mode: 'TAG' })}>By tag</button>
          <button type="button" aria-pressed={draft.mode === 'ALL_MANAGED'} onClick={() => update({ mode: 'ALL_MANAGED' })}>All managed</button>
        </div>

        {draft.mode === 'INSTANCES' && <>
          <p className="xp-muted">Configured IDs stay in the draft even if the instance is not in today’s discovery results. Uncheck an ID only when you intend to remove it from monitoring.</p>
          <ul style={{ listStyle: 'none', margin: 0, padding: 0, display: 'grid', gap: 5 }}>
            {inRegion.map((candidate) => <li key={candidate.instanceId}><label className="xp-row">
              <input type="checkbox" aria-label={`Target ${candidate.instanceId}`} checked={draft.ids.includes(candidate.instanceId)} onChange={(event) => update({ ids: event.target.checked ? [...draft.ids, candidate.instanceId] : draft.ids.filter((id) => id !== candidate.instanceId) })} />
              <strong>{candidate.name || candidate.instanceId}</strong><span className="xp-mono xp-muted">{candidate.instanceId}</span><span className="xp-muted">{candidate.state} · {candidate.ssmManaged === true ? 'SSM online' : candidate.ssmManaged === false ? 'not SSM online' : 'SSM unknown'}</span>
            </label></li>)}
            {undiscoveredIds.map((id) => <li key={id}><label className="xp-row">
              <input type="checkbox" aria-label={`Keep configured ${id}`} checked onChange={() => update({ ids: draft.ids.filter((value) => value !== id) })} />
              <span className="xp-mono">{id}</span><span className="xp-muted">Configured, not currently discovered</span>
            </label></li>)}
          </ul>
        </>}

        {draft.mode === 'TAG' && <>
          <div className="xp-row">
            <div className="xp-field"><label htmlFor={`manage-tag-key-${region.region}`}>Tag key</label><input id={`manage-tag-key-${region.region}`} className="xp-input" value={draft.tagKey} onChange={(event) => update({ tagKey: event.target.value })} /></div>
            <div className="xp-field"><label htmlFor={`manage-tag-value-${region.region}`}>Tag value (optional)</label><input id={`manage-tag-value-${region.region}`} className="xp-input" value={draft.tagValue} onChange={(event) => update({ tagValue: event.target.value })} /></div>
          </div>
          {originalTagIds.length > 0 && <>
            <p className="xp-muted" style={{ marginBottom: 4 }}>Also monitored by instance ID (no tag). Uncheck one only to stop monitoring it.</p>
            <ul style={{ listStyle: 'none', margin: 0, padding: 0, display: 'grid', gap: 5 }}>
              {originalTagIds.map((id) => <li key={id}><label className="xp-row">
                <input type="checkbox" aria-label={`Keep ${id} by instance ID`} checked={draft.tagIds.includes(id)} onChange={(event) => update({ tagIds: event.target.checked ? originalTagIds.filter((value) => value === id || draft.tagIds.includes(value)) : draft.tagIds.filter((value) => value !== id) })} />
                {nameOf(id) && <strong>{nameOf(id)}</strong>}<span className="xp-mono xp-muted">{id}</span>
              </label></li>)}
            </ul>
          </>}
        </>}

        {draft.mode === 'ALL_MANAGED' && <label className="xp-row"><input type="checkbox" checked={draft.confirmAll} onChange={(event) => update({ confirmAll: event.target.checked })} />
          I understand every SSM-managed instance in {region.region}, including instances launched later, will be targeted.</label>}

        {validation && <p className="xp-err" role="alert">{validation}</p>}
        {pending && !changed && <p className="xp-muted">Review the pending replacement again to reopen its AWS approval link.</p>}
        {!pending && !changed && !canCreateStack && <p className="xp-muted">Change the target before reviewing a replacement.</p>}
        {!pending && !changed && canCreateStack && <p className="xp-muted">The target is unchanged, but you can review it to create the missing regional stack.</p>}
        <div className="xp-row" style={{ marginTop: 14 }}>
          <button type="button" className="xp-btn xp-btn--danger" disabled={!!validation || (!changed && !canCreateStack && !pending)} onClick={() => setConfirming(true)}>{pending ? 'Review pending replacement' : 'Review replacement'}</button>
          <button type="button" className="xp-btn" onClick={onClose}>Cancel</button>
        </div>
      </Card>

      {confirming && <Card title="Confirm complete target replacement" id="xp-manage-confirm">
        <div className="xp-banner xp-banner--crit" role="alert"><strong>This replaces the complete target rule for {region.region}.</strong> Any removed instance can stop being monitored after the AWS stack update. This is separate from Add EC2.</div>
        {region.targetMode === 'INSTANCES' && draft.mode === 'INSTANCES' ? <>
          <p><strong>Removed IDs:</strong> {removedIds.length ? removedIds.join(', ') : 'none'}</p>
          <p><strong>Added IDs:</strong> {addedIds.length ? addedIds.join(', ') : 'none'}</p>
          <p><strong>Retained IDs:</strong> {draft.ids.filter((id) => originalIds.includes(id)).join(', ') || 'none'}</p>
        </> : <>
          <p><strong>Old target rule:</strong> {oldRule}</p>
          <p><strong>New target rule:</strong> {newRule}</p>
          {draft.mode === 'TAG' && removedTagIds.length > 0 && <p><strong>Stop monitoring (no longer listed by ID):</strong> {removedTagIds.join(', ')}</p>}
        </>}
        {save.error && <ErrorState error={save.error} compact />}
        <div className="xp-row">
          <button type="button" className="xp-btn xp-btn--danger" disabled={save.isPending} onClick={() => save.mutate()}>{save.isPending ? 'Saving replacement' : `Confirm replacement for ${region.region}`}</button>
          <button type="button" className="xp-btn" disabled={save.isPending} onClick={() => setConfirming(false)}>Back</button>
        </div>
      </Card>}
    </div>
  );
};

export const ManageExistingEc2: React.FC<ManageExistingEc2Props> = ({ accountId, overview, onClose }) => {
  const candidates = useInstanceCandidates(accountId);
  const configured = overview.regions.filter((region) => region.configured !== false);
  const [regionName, setRegionName] = useState(configured[0]?.region ?? '');
  const region = configured.find((item) => item.region === regionName) ?? configured[0];

  if (candidates.isLoading && !candidates.data) return <SkeletonBlock height={320} label="Loading existing EC2 targets" />;
  if (candidates.error) return <ErrorState error={candidates.error} onRetry={() => { void candidates.refetch(); }} />;
  if (!region) return <Card title="Manage existing EC2"><p>No persisted regional target rule is available. Use Add EC2 to add an eligible discovered instance.</p><button type="button" className="xp-btn" onClick={onClose}>Close</button></Card>;

  return (
    <div className="xp-grid">
      <Card title="Manage existing monitored EC2" id="xp-manage-region">
        <p style={{ marginTop: 0 }}>Removal and target-rule replacement happen here, one region at a time. Use Add EC2 when you only want to add instances.</p>
        <div className="xp-field" style={{ maxWidth: 320 }}><label htmlFor="xp-manage-region-select">Region</label>
          <select id="xp-manage-region-select" className="xp-select" value={region.region} onChange={(event) => setRegionName(event.target.value)}>
            {configured.map((item) => <option key={item.region} value={item.region}>{item.region}</option>)}
          </select>
        </div>
      </Card>
      <RegionEditor key={region.region} accountId={accountId} region={region} candidates={candidates.data?.items ?? []} onClose={onClose} />
    </div>
  );
};
