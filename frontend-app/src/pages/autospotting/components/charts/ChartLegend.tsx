import React from 'react';
import type { ChartSeries } from './TimeSeriesChart';
import { LEGEND_DOT } from './series';
import { MUTED } from '../theme';
/** Colour key for a chart; the colour is always paired with the series name. */
const ChartLegend: React.FC<{ series: ChartSeries[]; dots?: Record<string, string> }> = ({ series, dots = LEGEND_DOT }) => (
  <ul className={`flex flex-wrap items-center gap-3 text-[11px] ${MUTED}`} aria-label="Legend">
    {series.map(s => (
      <li key={s.label} className="inline-flex items-center gap-1">
        <span aria-hidden="true" className={`inline-block h-2 w-2 rounded-full ${dots[s.label] ?? 'bg-neutral-900'}`} />
        {s.label}
      </li>
    ))}
  </ul>
);
export default ChartLegend;
