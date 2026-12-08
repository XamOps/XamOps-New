/**
 * "Save as account default" on a draft invoice.
 *
 * Lists what would be saved so the admin can choose:
 * - every rate on this draft, ticked, so it applies to each new draft for the account;
 * - rates that can't be saved, greyed out with the reason;
 * - rates saved for the account now that this draft doesn't have, unticked, so saving
 *   removes them unless the admin ticks one to keep it.
 *
 * The server works out what each rate would save as (a single charge is found on other
 * drafts by service, region, usage type and description) and refuses choices that would
 * cover the same charges twice. Drafts that already exist never change.
 */

import React, { useEffect, useMemo, useState } from 'react';
import { apiFetch } from '../../utils/apiClient';
import { DialogPanel, DialogRoot } from '../ui';

/** One rate on the draft, as the server would save it. */
export interface DraftRateOption {
  pricingId: number;
  scopeLabel: string;
  lineScope: boolean;
  unitRate: number;
  rateUnit: string | null;
  excludeFromOverallDiscount: boolean;
  fromAccountDefault: boolean;
  saveable: boolean;
  /** Why it can't be saved, when it can't. */
  reason: string | null;
  /** A saved rate has the same scope; saving this replaces it. */
  replacesSaved: boolean;
}

/** A rate saved for the account now that the draft doesn't have. */
export interface OtherSavedRate {
  id: number;
  scopeLabel: string;
  lineScope: boolean;
  unitRate: number;
  rateUnit: string | null;
  excludeFromOverallDiscount: boolean;
}

export interface SavePreview {
  invoiceId: number;
  cloudAccountId: number;
  accountName: string;
  savedRateCount: number;
  draftRates: DraftRateOption[];
  otherSavedRates: OtherSavedRate[];
}

/** What the save did, for the page's notice. */
export interface SaveResult {
  saved: number;
  kept: number;
  removed: number;
}

interface Props {
  isOpen: boolean;
  invoiceId: number;
  accountName: string;
  onClose: () => void;
  onSaved: (result: SaveResult) => void;
}

const URL_OF = (invoiceId: number) => `/api/admin/invoices/${invoiceId}/private-pricing/save-as-account-default`;

/** "$0.15", "$0.0000123": a rate keeps its own precision. */
const rateText = (value: number): string =>
  '$' + value.toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 10 });

const messageFrom = async (res: Response, fallback: string): Promise<string> => {
  const body = await res.json().catch(() => null);
  if (typeof body?.message === 'string' && body.message) return body.message;
  if (res.status === 403) return 'You don’t have permission to save rates for this account.';
  return `${fallback} (server responded ${res.status})`;
};

const plural = (n: number, one: string, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;

const RateDetail: React.FC<{ rate: { unitRate: number; rateUnit: string | null; excludeFromOverallDiscount: boolean } }> = ({ rate }) => (
  <span className="text-[12px] inv-muted">
    <span className="inv-num">{rateText(rate.unitRate)}</span>
    {rate.rateUnit ? ` / ${rate.rateUnit}` : ' per unit'}
    {rate.excludeFromOverallDiscount ? ' · shielded from the overall discount' : ' · overall discount applies'}
  </span>
);

const SaveRatesAsDefaultDialog: React.FC<Props> = ({ isOpen, invoiceId, accountName, onClose, onSaved }) => {
  const [preview, setPreview] = useState<SavePreview | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [selected, setSelected] = useState<Set<number>>(new Set());
  const [keep, setKeep] = useState<Set<number>>(new Set());

  useEffect(() => {
    if (!isOpen) return;
    let cancelled = false;
    setPreview(null);
    setError(null);
    setLoading(true);
    (async () => {
      try {
        const res = await apiFetch(URL_OF(invoiceId), { credentials: 'include' });
        if (!res.ok) throw new Error(await messageFrom(res, 'The rates couldn’t be loaded.'));
        const body: SavePreview = await res.json();
        if (cancelled) return;
        setPreview(body);
        // Everything on the draft that can be saved starts ticked; saved rates the draft
        // doesn't have start unticked, so they go unless the admin keeps them.
        setSelected(new Set(body.draftRates.filter(r => r.saveable).map(r => r.pricingId)));
        setKeep(new Set());
      } catch (err) {
        if (!cancelled) setError(err instanceof Error ? err.message : 'The rates couldn’t be loaded.');
      } finally {
        if (!cancelled) setLoading(false);
      }
    })();
    return () => { cancelled = true; };
  }, [isOpen, invoiceId]);

  const toggle = (setter: React.Dispatch<React.SetStateAction<Set<number>>>, id: number) =>
    setter(prev => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id); else next.add(id);
      return next;
    });

  const summary = useMemo(() => {
    if (!preview) return null;
    const fromDraft = preview.draftRates.filter(r => selected.has(r.pricingId)).length;
    const kept = preview.otherSavedRates.filter(r => keep.has(r.id)).length;
    // Saved rates the account loses: the ones not kept, and the ones a draft rate would
    // have replaced but that rate is unticked.
    const removed = preview.otherSavedRates.filter(r => !keep.has(r.id)).length
      + preview.draftRates.filter(r => r.replacesSaved && !selected.has(r.pricingId)).length;
    return { fromDraft, kept, total: fromDraft + kept, removed };
  }, [preview, selected, keep]);

  const save = async () => {
    if (!preview) return;
    setSaving(true);
    setError(null);
    try {
      const res = await apiFetch(URL_OF(invoiceId), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        credentials: 'include',
        body: JSON.stringify({
          pricingIds: preview.draftRates.filter(r => selected.has(r.pricingId)).map(r => r.pricingId),
          keepRuleIds: preview.otherSavedRates.filter(r => keep.has(r.id)).map(r => r.id),
        }),
      });
      if (!res.ok) throw new Error(await messageFrom(res, 'The rates couldn’t be saved for this account.'));
      const body = await res.json();
      onSaved({
        saved: Number(body?.saved ?? 0),
        kept: Number(body?.kept ?? 0),
        removed: Number(body?.removed ?? 0),
      });
    } catch (err) {
      setError(err instanceof Error ? err.message : 'The rates couldn’t be saved for this account.');
    } finally {
      setSaving(false);
    }
  };

  const unsaveable = preview?.draftRates.filter(r => !r.saveable) ?? [];
  const saveableRates = preview?.draftRates.filter(r => r.saveable) ?? [];

  return (
    <DialogRoot isOpen={isOpen} onClose={saving ? () => undefined : onClose} maxWidth="max-w-2xl">
      <DialogPanel
        title={`Save rates for ${accountName}`}
        onClose={saving ? () => undefined : onClose}
        footer={
          <>
            {summary && (
              <span className="mr-auto self-center text-[12.5px] inv-muted" role="status">
                {summary.total === 0
                  ? 'No rates will be saved.'
                  : `${plural(summary.total, 'rate')} will be saved`}
                {summary.removed > 0 && ` · ${plural(summary.removed, 'saved rate')} removed`}
              </span>
            )}
            <button type="button" className="inv-btn inv-btn--ghost" onClick={onClose} disabled={saving}>
              Cancel
            </button>
            <button
              type="button"
              className="inv-btn inv-btn--primary"
              onClick={save}
              disabled={!preview || saving || (summary?.total === 0 && summary?.removed === 0)}
            >
              {saving ? <><i className="fas fa-spinner fa-spin" aria-hidden="true" /> Saving…</> : 'Save'}
            </button>
          </>
        }
      >
        <div className="space-y-4">
          <p className="text-[12.5px] inv-muted leading-relaxed">
            Ticked rates apply to every new draft for this account, with the same discount checkbox.
            A single-charge rate is found on each new draft by its service, region, usage type and
            description; when no charge matches, the draft says so. Drafts that already exist don&rsquo;t change.
          </p>

          {error && (
            <div className="inv-alert inv-alert--error" role="alert">
              <i className="fas fa-exclamation-circle" aria-hidden="true" />
              <p className="flex-1">{error}</p>
            </div>
          )}

          {loading && (
            <div className="space-y-2" aria-busy="true">
              <div className="inv-shimmer" style={{ width: '100%', height: 36 }} />
              <div className="inv-shimmer" style={{ width: '100%', height: 36 }} />
            </div>
          )}

          {preview && (
            <>
              <fieldset>
                <legend className="inv-field-label">Rates on this draft</legend>
                {saveableRates.length === 0 ? (
                  <p className="text-[12.5px] inv-muted">This draft has no rates that can be saved.</p>
                ) : (
                  <ul className="space-y-2">
                    {saveableRates.map(r => (
                      <li key={r.pricingId}>
                        <label className="flex items-start gap-2.5 cursor-pointer">
                          <input
                            type="checkbox"
                            className="mt-1"
                            checked={selected.has(r.pricingId)}
                            disabled={saving}
                            onChange={() => toggle(setSelected, r.pricingId)}
                            aria-label={`Save ${r.scopeLabel}`}
                          />
                          <span className="min-w-0">
                            <span className="block text-[13px] break-words" style={{ color: 'var(--inv-ink)' }}>
                              {r.scopeLabel}
                              {r.lineScope && <span className="inv-pill inv-pill--type ml-2">Single charge</span>}
                              {r.fromAccountDefault && <span className="inv-pill inv-pill--saved ml-1">Saved</span>}
                            </span>
                            <RateDetail rate={r} />
                            {r.replacesSaved && (
                              <span className="block text-[12px] inv-muted">
                                {selected.has(r.pricingId)
                                  ? 'Replaces the rate saved for these charges now.'
                                  : 'The rate saved for these charges now will be removed.'}
                              </span>
                            )}
                          </span>
                        </label>
                      </li>
                    ))}
                  </ul>
                )}
              </fieldset>

              {unsaveable.length > 0 && (
                <fieldset>
                  <legend className="inv-field-label">Can&rsquo;t be saved</legend>
                  <ul className="space-y-2">
                    {unsaveable.map(r => (
                      <li key={r.pricingId} className="flex items-start gap-2.5 opacity-70">
                        <input type="checkbox" className="mt-1" checked={false} disabled aria-label={`${r.scopeLabel} can't be saved`} />
                        <span className="min-w-0">
                          <span className="block text-[13px] break-words" style={{ color: 'var(--inv-ink)' }}>
                            {r.scopeLabel}
                            {r.lineScope && <span className="inv-pill inv-pill--type ml-2">Single charge</span>}
                          </span>
                          <span className="block text-[12px] inv-muted">Not saved: {r.reason}</span>
                        </span>
                      </li>
                    ))}
                  </ul>
                </fieldset>
              )}

              {preview.otherSavedRates.length > 0 && (
                <fieldset>
                  <legend className="inv-field-label">Saved now, not on this draft</legend>
                  <p className="text-[12px] inv-muted mb-2">
                    These are removed when you save. Tick one to keep applying it to new drafts.
                  </p>
                  <ul className="space-y-2">
                    {preview.otherSavedRates.map(r => (
                      <li key={r.id}>
                        <label className="flex items-start gap-2.5 cursor-pointer">
                          <input
                            type="checkbox"
                            className="mt-1"
                            checked={keep.has(r.id)}
                            disabled={saving}
                            onChange={() => toggle(setKeep, r.id)}
                            aria-label={`Keep ${r.scopeLabel}`}
                          />
                          <span className="min-w-0">
                            <span className="block text-[13px] break-words" style={{ color: 'var(--inv-ink)' }}>
                              {r.scopeLabel}
                              {r.lineScope && <span className="inv-pill inv-pill--type ml-2">Single charge</span>}
                            </span>
                            <RateDetail rate={r} />
                          </span>
                        </label>
                      </li>
                    ))}
                  </ul>
                </fieldset>
              )}
            </>
          )}
        </div>
      </DialogPanel>
    </DialogRoot>
  );
};

export default SaveRatesAsDefaultDialog;
