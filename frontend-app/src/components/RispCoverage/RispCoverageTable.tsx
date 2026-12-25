import React from 'react';
import { RiCoverage, SpCoverage } from '../../hooks/useRispCoverage';
interface RispCoverageTableProps {
  title: string;
  type: 'ri' | 'sp';
  data: RiCoverage[] | SpCoverage[];
}
const TH = 'px-4 py-2.5 text-[11px] font-semibold uppercase tracking-wide text-neutral-600';
const RispCoverageTable: React.FC<RispCoverageTableProps> = ({ title, type, data }) => {
  const isRiTable = type === 'ri';
  const riData = isRiTable ? (data as RiCoverage[]) : [];
  const spData = !isRiTable ? (data as SpCoverage[]) : [];
  return (
    <section className="rounded-lg border border-neutral-200 bg-white" aria-label={title}>
      <div className="flex items-center justify-between border-b border-neutral-100 px-4 py-3">
        <h3 className="text-[13px] font-semibold text-neutral-900">{title}</h3>
        <span className="text-[12px] text-neutral-600">
          {data.length} {data.length === 1 ? 'item' : 'items'}
        </span>
      </div>
      <div className="overflow-x-auto">
        <table className="w-full text-left text-[13px] text-neutral-900">
          <thead className="bg-neutral-50">
            {isRiTable ? (
              <tr>
                <th className={TH}>Instance Type</th>
                <th className={TH}>Region/AZ</th>
                <th className={`${TH} text-right`}>Coverage</th>
              </tr>
            ) : (
              <tr>
                <th className={TH}>Plan Type</th>
                <th className={`${TH} text-right`}>Coverage</th>
              </tr>
            )}
          </thead>
          <tbody className="divide-y divide-neutral-100">
            {isRiTable
              ? riData.map((item, index) => (
                  <tr key={`${item.instanceType}-${item.availabilityZone}-${index}`} className="hover:bg-neutral-50">
                    <td className="px-4 py-2.5 font-mono text-[12px]">{item.instanceType}</td>
                    <td className="px-4 py-2.5 text-neutral-600">
                      {item.region}
                      <span className="block text-[12px] text-neutral-500">{item.availabilityZone}</span>
                    </td>
                    <td className="px-4 py-2.5 text-right font-semibold tabular-nums">{item.coveragePercent.toFixed(1)}%</td>
                  </tr>
                ))
              : spData.map((item, index) => (
                  <tr key={`${item.planType}-${index}`} className="hover:bg-neutral-50">
                    <td className="px-4 py-2.5">{item.planType}</td>
                    <td className="px-4 py-2.5 text-right font-semibold tabular-nums">{item.coveragePercent.toFixed(1)}%</td>
                  </tr>
                ))}
            {data.length === 0 && (
              <tr>
                <td colSpan={isRiTable ? 3 : 2} className="px-4 py-6 text-center text-neutral-600">
                  {isRiTable ? 'No active RI coverage.' : 'No active SP coverage.'}
                </td>
              </tr>
            )}
          </tbody>
        </table>
      </div>
    </section>
  );
};
export default RispCoverageTable;
