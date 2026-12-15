import React, { useEffect, useRef, useState } from 'react';
import { useMutation } from '@tanstack/react-query';
import { xampulseSetupApi } from '../../../api/xampulseSetupApi';
import { XpApiError } from '../../../api/xampulseErrors';
import type { XpStackApplyResult, XpStackLink } from '../../../types/xampulse';
import { ErrorState } from '../ui/ui';

export const STACK_POLL_MS = 4000;
const MAX_WATCH_MS = 10 * 60 * 1000;
/** How long AWS may take to prepare the change before XamOps stops asking. Nothing runs until it is prepared. */
const MAX_PREPARE_MS = 5 * 60 * 1000;
/** Lost requests in a row (no answer at all) tolerated while asking about a prepared change. */
const MAX_LOST_REQUESTS = 3;
/** Polls without seeing the update start after which a terminal status is taken at face value. */
const SETTLE_POLLS = 3;

export type ApplyPhase = 'running' | 'done' | 'failed';

/**
 * Reads one CloudFormation status while following an update XamOps started. A status from before the update (the
 * previous UPDATE_COMPLETE, or an older rollback) is not the answer until the update has been seen running, or a few
 * polls went by without it.
 */
export function applyPhase(status: string | undefined, sawProgress: boolean, polls: number): ApplyPhase {
  if (!status) return 'running';
  const settled = sawProgress || polls >= SETTLE_POLLS;
  if (status.includes('ROLLBACK') || status.endsWith('_FAILED')) return settled ? 'failed' : 'running';
  if (status.endsWith('_IN_PROGRESS')) return 'running';
  if (status.endsWith('_COMPLETE')) return settled ? 'done' : 'running';
  return 'running';
}

interface Watch { phase: ApplyPhase | 'slow'; status?: string; events: string[] }

const wait = (ms: number) => new Promise<void>((resolve) => { window.setTimeout(resolve, ms); });

/**
 * Asks XamOps to apply the target, then keeps asking with the change set's name while AWS prepares it: preparing can
 * take a minute, longer than one request may, so each answer comes back within seconds.
 */
export async function applyUntilPrepared(accountId: number, region: string, pollMs: number,
  now: () => number = Date.now): Promise<XpStackApplyResult> {
  const started = now();
  let result = await xampulseSetupApi.applyStack(accountId, region);
  let lost = 0;
  while (result.status === 'PREPARING' && result.changeSet) {
    if (now() - started > MAX_PREPARE_MS) {
      throw new Error('AWS is taking unusually long to prepare the change. Nothing was applied. Try again in a few minutes.');
    }
    await wait(pollMs);
    try {
      result = await xampulseSetupApi.applyStack(accountId, region, result.changeSet);
      lost = 0;
    } catch (e) {
      // No answer at all (status 0) is a dropped request, not a refusal: ask again with the same change set.
      if (!(e instanceof XpApiError && e.status === 0) || ++lost > MAX_LOST_REQUESTS) throw e;
    }
  }
  return result;
}

/**
 * One click instead of the AWS console: XamOps prepares the stack change, checks it only touches install jobs,
 * applies it, and follows it until AWS finishes. When XamOps may not (no grant yet, or the change also touches the
 * install document or a permission) the reason is shown with the console steps, which {@code manual} renders.
 */
export const StackApply: React.FC<{
  accountId: number;
  link: XpStackLink;
  manual: (link: XpStackLink) => React.ReactNode;
  onApplied?: () => void;
  /** Interval between stack status reads while AWS applies the change. */
  pollMs?: number;
}> = ({ accountId, link, manual, onApplied, pollMs = STACK_POLL_MS }) => {
  const [showManual, setShowManual] = useState(false);
  const [watch, setWatch] = useState<Watch | null>(null);
  const applied = useRef(onApplied);
  applied.current = onApplied;
  const apply = useMutation({ mutationFn: () => applyUntilPrepared(accountId, link.region, pollMs) });
  const result = apply.data;

  useEffect(() => {
    if (result?.status !== 'APPLYING') return undefined;
    let stopped = false;
    let timer: number | undefined;
    let polls = 0;
    let sawProgress = false;
    const started = Date.now();
    setWatch({ phase: 'running', events: [] });
    const tick = async () => {
      if (stopped) return;
      polls += 1;
      try {
        const stack = (await xampulseSetupApi.stackStatus(accountId, link.region)).find((s) => s.region === link.region);
        const status = stack?.status;
        if (status && status.endsWith('_IN_PROGRESS') && !status.includes('ROLLBACK')) sawProgress = true;
        const phase = applyPhase(status, sawProgress, polls);
        if (stopped) return;
        setWatch({ phase, status, events: stack?.events ?? [] });
        if (phase === 'done') {
          applied.current?.();
          return;
        }
        if (phase === 'failed') {
          setShowManual(true);
          return;
        }
      } catch {
        // A failed read is not a result; keep following the update.
      }
      if (Date.now() - started > MAX_WATCH_MS) {
        setWatch((w) => ({ events: w?.events ?? [], status: w?.status, phase: 'slow' }));
        return;
      }
      timer = window.setTimeout(() => { void tick(); }, pollMs);
    };
    timer = window.setTimeout(() => { void tick(); }, pollMs);
    return () => {
      stopped = true;
      window.clearTimeout(timer);
    };
  }, [result, accountId, link.region, pollMs]);

  const retry = () => {
    apply.reset();
    setWatch(null);
    setShowManual(false);
  };
  const manualLink = result?.status === 'APPROVE_IN_AWS' && result.stackLink ? result.stackLink : link;
  const changes = result?.changes ?? [];

  return (
    <div style={{ marginTop: 10 }}>
      {!result && (
        <>
          <p style={{ margin: '6px 0' }}>
            XamOps updates the stack in AWS for you. It only changes which instances run the XamPulse install job, and AWS
            records the change in the stack&apos;s events.
          </p>
          <div className="xp-row">
            <button type="button" className="xp-btn xp-btn--primary" disabled={apply.isPending} onClick={() => apply.mutate()}>
              {apply.isPending ? `Updating the stack in ${link.region}…` : `Update stack in ${link.region}`}
            </button>
            {!showManual && (
              <button type="button" className="xp-btn xp-btn--ghost xp-btn--sm" onClick={() => setShowManual(true)}>
                Do it in the AWS console instead
              </button>
            )}
          </div>
          {apply.isPending && <p className="xp-muted" role="status" style={{ margin: '6px 0 0' }}>AWS is preparing the change. This can take a minute.</p>}
          {apply.error && <div style={{ marginTop: 10 }}><ErrorState error={apply.error} compact title="Could not update the stack from XamOps." /></div>}
        </>
      )}

      {result?.status === 'APPLYING' && (
        <div className="xp-banner" role="status">
          {changes.length > 0 && <p style={{ margin: '0 0 6px' }}>AWS is changing: {changes.map((c) => `${c.action === 'Add' ? 'add' : c.action === 'Remove' ? 'remove' : 'update'} ${c.what}`).join('; ')}.</p>}
          {(!watch || watch.phase === 'running') && <p style={{ margin: 0 }}>Updating in AWS{watch?.status ? ` (${watch.status})` : ''}…</p>}
          {watch?.phase === 'done' && <p style={{ margin: 0 }}><strong>Done.</strong> AWS updated the stack. The agent installs on the added instances within a few minutes, then they show in Hosts.</p>}
          {watch?.phase === 'slow' && <p style={{ margin: 0 }}>AWS is still working on it{watch.status ? ` (${watch.status})` : ''}. Check Setup again in a few minutes.</p>}
        </div>
      )}
      {result?.status === 'APPLYING' && watch?.phase === 'failed' && (
        <div className="xp-banner xp-banner--warn" role="alert" style={{ marginTop: 8 }}>
          <strong>AWS could not apply the change and rolled the stack back{watch.status ? ` (${watch.status})` : ''}.</strong>
          {watch.events.length > 0 && <ul style={{ margin: '6px 0' }}>{watch.events.map((e) => <li key={e} className="xp-mono" style={{ wordBreak: 'break-word' }}>{e}</li>)}</ul>}
          <p style={{ margin: '6px 0 0' }}>Nothing else changed. Approve it in the AWS console below, or <button type="button" className="xp-btn xp-btn--ghost xp-btn--sm" onClick={retry}>try again</button>.</p>
        </div>
      )}
      {result?.status === 'ALREADY_APPLIED' && (
        <p className="xp-banner xp-banner--ok" role="status">AWS already runs this. Nothing needed changing.</p>
      )}
      {result?.status === 'APPROVE_IN_AWS' && (
        <div className="xp-banner xp-banner--warn" role="alert">
          <strong>Approve this one in AWS.</strong>
          <p style={{ margin: '6px 0 0' }}>{result.reason}</p>
        </div>
      )}

      {(showManual || result?.status === 'APPROVE_IN_AWS') && manual(manualLink)}
    </div>
  );
};

export default StackApply;
