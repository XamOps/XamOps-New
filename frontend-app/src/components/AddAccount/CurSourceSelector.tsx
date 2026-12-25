import React, { useEffect, useState } from 'react';
import { listAvailableCurSources, type AvailableCurSource } from '../../api/curSourceApi';
import type { AwsBillingSource } from '../../types/curSource';
import { Banner, Field, MUTED, OptionCard, SELECT, TextField } from '../Accounts/kit';

/**
 * Chooses where an AWS account's cost data comes from.
 *
 * The options are not cosmetic: picking the wrong one is the single failure this feature is designed
 * around. An account pointed at a report that does not contain it produces a query that succeeds and
 * matches nothing, which renders as $0 spend, indistinguishable from an account that spent nothing.
 * So "no CUR is possible" is an explicit choice rather than the absence of one.
 */

export interface CurSourceSelection {
  billingSource: AwsBillingSource;
  /** Set for XAMMER_MPA_CUR: which of the connected payer reports this account sits under. */
  curSourceId?: number;
  /** Set for OWN_CUR / EXISTING_CUR. */
  bucket?: string;
  prefix?: string;
  reportName?: string;
  region?: string;
}

interface CurSourceSelectorProps {
  value: CurSourceSelection;
  onChange: (selection: CurSourceSelection) => void;
}

interface OptionMeta {
  key: AwsBillingSource;
  title: string;
  blurb: string;
}

const OPTIONS: OptionMeta[] = [
  // TEMPORARILY HIDDEN: only "Create a report in this account" (OWN_CUR) is offered for now.
  // Re-enable the options below here (and revert the default in AwsFlow.tsx) to bring them back.
  // {
  //   key: 'XAMMER_MPA_CUR',
  //   title: 'Billed through Xammer',
  //   blurb: 'This account is billed through Xammer. Its costs are already in the payer account’s report, so there is nothing to deploy.',
  // },
  {
    key: 'OWN_CUR',
    title: 'Create a report in this account',
    blurb: 'For a standalone account, or one whose payer Xammer doesn’t manage. XamOps creates the report and its S3 bucket in us-east-1 once the account connects. Nothing extra to launch.',
  },
  // {
  //   key: 'EXISTING_CUR',
  //   title: 'Use a report you already have',
  //   blurb: 'Point XamOps at an existing report so you don’t pay to store a second copy. XamOps reads what it contains rather than assuming.',
  // },
  // {
  //   key: 'COST_EXPLORER_ONLY',
  //   title: 'No report available',
  //   blurb: 'Use the Cost Explorer API. Choose this when the payer never enabled linked-account billing access, so no report is possible.',
  // },
];

const CurSourceSelector: React.FC<CurSourceSelectorProps> = ({ value, onChange }) => {
  const [payerSources, setPayerSources] = useState<AvailableCurSource[]>([]);
  const [loadError, setLoadError] = useState('');
  const [loading, setLoading] = useState(true);
  const offersPayer = OPTIONS.some((o) => o.key === 'XAMMER_MPA_CUR');

  useEffect(() => {
    // Payer reports only matter to the "Billed through Xammer" option.
    if (!offersPayer) {
      setLoading(false);
      return undefined;
    }
    let cancelled = false;
    listAvailableCurSources()
      .then((all) => { if (!cancelled) setPayerSources(all); })
      .catch((e: Error) => { if (!cancelled) setLoadError(e.message); })
      .finally(() => { if (!cancelled) setLoading(false); });
    return () => { cancelled = true; };
  }, [offersPayer]);

  const set = (patch: Partial<CurSourceSelection>) => onChange({ ...value, ...patch });

  const selectOption = (key: AwsBillingSource) => {
    // Clear fields of the previous option, so a stale bucket from an abandoned choice cannot be
    // submitted with a different billing source.
    onChange({ billingSource: key, curSourceId: key === 'XAMMER_MPA_CUR' ? payerSources[0]?.id : undefined });
  };

  return (
    <div className="space-y-2">
      {OPTIONS.map((option) => {
        const selected = value.billingSource === option.key;
        const payerUnavailable = option.key === 'XAMMER_MPA_CUR' && !loading && (!!loadError || payerSources.length === 0);
        return (
          <OptionCard
            key={option.key}
            name="cost-source"
            value={option.key}
            checked={selected}
            onSelect={() => selectOption(option.key)}
            disabled={payerUnavailable}
            title={option.title}
            description={option.blurb}
          >
            {option.key === 'XAMMER_MPA_CUR' && !loading && loadError && (
              <p className="m-0 mt-1 text-[12px] text-[#b42318]">Couldn’t load payer reports, so this can’t be chosen. {loadError}</p>
            )}
            {option.key === 'XAMMER_MPA_CUR' && !loading && !loadError && payerSources.length === 0 && (
              <p className="m-0 mt-1 text-[12px] text-[#a35a00]">No payer report is connected yet.</p>
            )}

            {selected && option.key === 'XAMMER_MPA_CUR' && payerSources.length > 0 && (
              <Field id="cur-source-id" label="Payer account report" hint="XamOps checks the account appears in the report before switching it over." className="mb-0 mt-3">
                {(describedBy) => (
                  <select
                    id="cur-source-id"
                    aria-describedby={describedBy}
                    className={`${SELECT} w-full`}
                    value={value.curSourceId ?? ''}
                    onChange={(e) => set({ curSourceId: Number(e.target.value) })}
                  >
                    {payerSources.map((s) => <option key={s.id} value={s.id}>{s.name} ({s.ownerAccountId})</option>)}
                  </select>
                )}
              </Field>
            )}

            {selected && option.key === 'EXISTING_CUR' && (
              <div className="mt-3">
                <TextField id="cur-bucket" label="S3 bucket" value={value.bucket ?? ''} onChange={(v) => set({ bucket: v })} placeholder="my-cur-bucket" mono />
                <div className="grid gap-x-3 sm:grid-cols-2">
                  <TextField id="cur-prefix" label="Prefix" optional value={value.prefix ?? ''} onChange={(v) => set({ prefix: v })} placeholder="cur" hint="Blank if delivered to the bucket root." mono />
                  <TextField id="cur-region" label="Bucket region" value={value.region ?? ''} onChange={(v) => set({ region: v })} placeholder="us-east-1" hint="Where the bucket is, not where the report was defined." mono />
                </div>
                <TextField id="cur-report" label="Report name" value={value.reportName ?? ''} onChange={(v) => set({ reportName: v })} placeholder="my-cur" hint="Exactly as it appears in Billing, then Cost and Usage Reports." mono />
                <p className={`m-0 text-[12px] ${MUTED}`}>
                  XamOps reads the report’s manifest for its granularity, format and whether it includes resource IDs. Features
                  that need more detail than it carries stay hidden rather than failing.
                </p>
              </div>
            )}

            {selected && option.key === 'COST_EXPLORER_ONLY' && (
              <p className="m-0 mt-2 text-[12px] text-[#a35a00]">
                Spend totals and service breakdowns still work. Resource-level cost, container cost allocation, effective
                savings rate and price-versus-volume analysis need a report and stay unavailable for this account.
              </p>
            )}
          </OptionCard>
        );
      })}

      {value.billingSource === 'OWN_CUR' && (
        <Banner tone="info" title="What to expect" className="!mt-4">
          The first report arrives within 24 hours and starts from the current month; earlier months are not backfilled.
          Until it lands, XamOps shows this account’s costs from Cost Explorer.
        </Banner>
      )}
    </div>
  );
};

export default CurSourceSelector;
