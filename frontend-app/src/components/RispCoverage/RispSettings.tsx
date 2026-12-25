import React, { useState, useEffect } from 'react';
import { gooeyToast } from 'goey-toast';
import apiClient from '../../utils/apiClient';
import {
  getCommitmentSettings,
  legacyRispRespectPath,
  legacySettingsPath,
  saveCommitmentSettings,
} from '../../api/autospottingApi';
import { AriaSwitch, AriaSlider } from '../ui';

interface RispSettingsProps {
  accountId: string | null;
  /** The XamOps account id: the shell's Commitments view reads and saves through the v2 API. */
  v2AccountId?: number | null;
  /** Called with the setting as shown, on load and on every edit (before it is saved). */
  onChange?: (policy: { respect: boolean; threshold: number }) => void;
  /** true: has RIs or Savings Plans; false: none found; null/undefined: unknown. */
  hasCommitments?: boolean | null;
}
interface Settings {
  respectRiSpCommitments: boolean;
  riSpUtilizationThreshold: number;
}

const RispSettings: React.FC<RispSettingsProps> = ({ accountId, v2AccountId, onChange, hasCommitments }) => {
  const [settings, setSettings] = useState<Settings>({
    respectRiSpCommitments: false,
    riSpUtilizationThreshold: 90,
  });
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [confirming, setConfirming] = useState(false);
  useEffect(() => {
    onChange?.({ respect: settings.respectRiSpCommitments, threshold: settings.riSpUtilizationThreshold });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [settings.respectRiSpCommitments, settings.riSpUtilizationThreshold]);

  // Fetch current settings
  useEffect(() => {
    if (!accountId && v2AccountId == null) return;

    const fetchSettings = async () => {
      setLoading(true);
      try {
        // The v2 body is the settings themselves; the legacy response wraps them in `data`.
        const stored = v2AccountId != null
          ? await getCommitmentSettings(v2AccountId)
          : (await apiClient.get(legacySettingsPath(accountId as string))).data;
        setSettings({
          respectRiSpCommitments: stored.respectRiSpCommitments || false,
          riSpUtilizationThreshold: stored.riSpUtilizationThreshold ?? 90,
        });
      } catch (error) {
        console.error('Failed to fetch settings:', error);
      } finally {
        setLoading(false);
      }
    };

    fetchSettings();
  }, [accountId, v2AccountId]);

  // Save settings
  const handleSave = async () => {
    if (!accountId && v2AccountId == null) return;

    setSaving(true);

    try {
      const payload = {
        respectRiSpCommitments: settings.respectRiSpCommitments,
        riSpUtilizationThreshold: settings.riSpUtilizationThreshold,
      };
      if (v2AccountId != null) await saveCommitmentSettings(v2AccountId, payload);
      else await apiClient.put(legacyRispRespectPath(accountId as string), payload);
      gooeyToast.success('Settings saved');
    } catch (error: any) {
      gooeyToast.error('Failed to save settings', {
        description: error.detail || error.response?.data?.error || 'Unknown error',
      });
    } finally {
      setSaving(false);
      setConfirming(false);
    }
  };

  if (!accountId && v2AccountId == null) return null;
  return (
    <section aria-label="Protect my commitments" className="rounded-lg border border-neutral-200 bg-white p-5">
      <h3 className="text-[13px] font-semibold text-neutral-900">Protect my commitments</h3>
      <p className="mt-1 text-[13px] text-neutral-600">
        Choose whether AutoSpotting waits to use Spot until your Reserved Instances and Savings Plans are well used.
      </p>
      {loading ? (
        <p role="status" className="mt-4 text-[13px] text-neutral-600">Loading settings...</p>
      ) : (
        <div className="mt-4 space-y-5">
          <AriaSwitch
            isSelected={settings.respectRiSpCommitments}
            onChange={(checked) => setSettings({ ...settings, respectRiSpCommitments: checked })}
            label="Respect RI/SP Commitments"
            description="When on, AutoSpotting only uses Spot when your RI and SP utilization is high."
          />
          <div className="rounded-lg border border-neutral-100 bg-neutral-50 p-4">
            <AriaSlider
              label="Utilization Threshold"
              value={settings.riSpUtilizationThreshold}
              onChange={(v) => setSettings({ ...settings, riSpUtilizationThreshold: v })}
              minValue={50}
              maxValue={100}
              step={5}
              isDisabled={!settings.respectRiSpCommitments}
              formatValue={(v) => `${v}%`}
              description="Use Spot only when the average of your RI and SP utilization is at or above this."
            />
          </div>
          {hasCommitments === false && (
            <p className="text-[12px] text-neutral-600" data-testid="no-commitments-note">
              No effect today, because the account has no commitments.
            </p>
          )}
          <div className="flex flex-wrap items-center justify-between gap-3 border-t border-neutral-100 pt-4">
            <p className="text-[12px] text-neutral-600">
              {settings.respectRiSpCommitments
                ? 'Protected: instances stay On-Demand when RI/SP are underused.'
                : 'Standard: AutoSpotting uses Spot whatever your RI/SP cover.'}
            </p>
            {!confirming ? (
              <button
                type="button"
                onClick={() => setConfirming(true)}
                disabled={saving}
                className="rounded-md bg-neutral-900 px-3.5 py-2 text-[13px] font-semibold text-white hover:bg-neutral-700 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-neutral-900 focus-visible:ring-offset-2 disabled:opacity-50"
              >
                Save settings
              </button>
            ) : (
              <div role="alertdialog" aria-label="Save these settings?" className="w-full rounded-lg border border-neutral-200 bg-white p-4">
                <p className="text-[13px] font-semibold text-neutral-900">Save these settings?</p>
                <p className="mt-1 text-[13px] text-neutral-600">
                  {settings.respectRiSpCommitments
                    ? `AutoSpotting will use Spot only when the average RI and SP utilization is at least ${settings.riSpUtilizationThreshold}%. Groups already on Spot are not changed.`
                    : 'AutoSpotting will use Spot whatever your RI and SP utilization is. Groups already on Spot are not changed.'}
                </p>
                <div className="mt-3 flex justify-end gap-2">
                  <button
                    type="button"
                    onClick={() => setConfirming(false)}
                    className="rounded-md border border-neutral-300 bg-white px-3.5 py-2 text-[13px] font-semibold text-neutral-900 hover:bg-neutral-100"
                  >
                    Cancel
                  </button>
                  <button
                    type="button"
                    onClick={() => void handleSave()}
                    disabled={saving}
                    className="rounded-md bg-neutral-900 px-3.5 py-2 text-[13px] font-semibold text-white hover:bg-neutral-700 disabled:opacity-50"
                  >
                    {saving ? 'Saving...' : 'Save'}
                  </button>
                </div>
              </div>
            )}
          </div>
        </div>
      )}
    </section>
  );
};
export default RispSettings;
