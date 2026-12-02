import React from 'react';
import { Icon } from '@iconify/react';
import type { RealizedRightsizingSummary } from '../../api/realizedRightsizingApi';

interface RealizedSavingsPanelProps {
  summary: RealizedRightsizingSummary | null;
  isLoading: boolean;
}

const formatMonth = (month: string): string => {
  const [year, m] = month.split('-').map(Number);
  if (!year || !m) return month;
  return new Date(Date.UTC(year, m - 1, 1)).toLocaleDateString('en-US', {
    month: 'long',
    year: 'numeric',
    timeZone: 'UTC',
  });
};

const formatDay = (iso: string): string => {
  const d = new Date(iso);
  return Number.isNaN(d.getTime())
    ? iso
    : d.toLocaleDateString('en-US', { day: 'numeric', month: 'short', timeZone: 'UTC' });
};

/**
 * This month's realized AWS rightsizing savings: recommendations that disappeared on Refresh
 * Analysis because the instance now runs exactly the recommended type.
 */
const RealizedSavingsPanel: React.FC<RealizedSavingsPanelProps> = ({ summary, isLoading }) => {
  const items = summary?.items ?? [];
  const total = summary?.totalMonthlySavings ?? 0;

  return (
    <div
      data-testid="realized-savings-panel"
      className="bg-white border border-[rgba(0,0,0,0.12)] rounded-xl shadow-sm overflow-hidden mb-4"
    >
      <div className="flex items-center gap-4 px-5 py-4">
        <div className="w-9 h-9 rounded-lg flex items-center justify-center flex-shrink-0 bg-emerald-50 border border-emerald-100">
          <Icon icon="mdi:check-decagram-outline" width={18} color="#059669" />
        </div>
        <div className="min-w-0">
          <p className="text-[11px] font-semibold uppercase tracking-wide text-[rgba(0,0,0,0.4)]">
            Realized savings{summary ? ` · ${formatMonth(summary.month)}` : ''}
          </p>
          <p className="text-[12px] text-[rgba(0,0,0,0.45)]">
            Recommendations applied as recommended, detected on Refresh Analysis. Resets on the 1st of each month.
          </p>
        </div>
        <div className="ml-auto text-right">
          {isLoading && !summary ? (
            <div className="h-5 w-20 bg-[rgba(0,0,0,0.06)] rounded animate-pulse" />
          ) : (
            <>
              <p data-testid="realized-savings-total" className="text-[18px] font-semibold text-emerald-600">
                ${total.toFixed(2)}
                <span className="text-[12px] font-medium text-[rgba(0,0,0,0.4)]">/mo</span>
              </p>
              <p className="text-[11px] text-[rgba(0,0,0,0.4)]">
                {items.length} instance{items.length !== 1 ? 's' : ''} rightsized
              </p>
            </>
          )}
        </div>
      </div>

      {items.length > 0 && (
        <div className="border-t border-[rgba(0,0,0,0.06)]">
          {items.map((item) => (
            <div
              key={`${item.instanceId}-${item.oldType}-${item.newType}`}
              className="grid grid-cols-12 items-center px-5 py-2.5 border-t border-[rgba(0,0,0,0.04)] first:border-t-0 text-[12px]"
            >
              <div className="col-span-5 min-w-0">
                <p className="font-semibold text-[rgba(0,0,0,0.85)] truncate">{item.instanceName || item.instanceId}</p>
                {item.instanceName && (
                  <p className="text-[11px] font-mono text-[rgba(0,0,0,0.35)] truncate">{item.instanceId}</p>
                )}
              </div>
              <div className="col-span-3 text-[rgba(0,0,0,0.55)]">
                {item.oldType} <span className="text-[rgba(0,0,0,0.3)]">→</span> {item.newType}
              </div>
              <div className="col-span-2 font-semibold text-emerald-600">${item.monthlySavings.toFixed(2)}/mo</div>
              <div className="col-span-2 text-right text-[11px] text-[rgba(0,0,0,0.4)]">
                Detected {formatDay(item.detectedAt)}
              </div>
            </div>
          ))}
        </div>
      )}
    </div>
  );
};

export default RealizedSavingsPanel;
