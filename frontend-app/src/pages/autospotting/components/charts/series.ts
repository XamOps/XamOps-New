import type { ChartSeries } from './TimeSeriesChart';
/** Spot is green and On-Demand is indigo in every running-instances graph. */
export const SPOT_SERIES: ChartSeries = { label: 'Spot', line: 'stroke-emerald-600', fill: 'fill-emerald-500' };
export const ON_DEMAND_SERIES: ChartSeries = { label: 'On-Demand', line: 'stroke-indigo-600', fill: 'fill-indigo-500' };
export const RUNNING_SERIES: ChartSeries[] = [SPOT_SERIES, ON_DEMAND_SERIES];
export const LEGEND_DOT: Record<string, string> = { Spot: 'bg-emerald-500', 'On-Demand': 'bg-indigo-500' };
