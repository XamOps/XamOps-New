import type { ChartSeries } from './TimeSeriesChart';
/** Spot is green and On-Demand is blue in every running-instances graph. */
export const SPOT_SERIES: ChartSeries = { label: 'Spot', line: 'stroke-green-600', fill: 'fill-green-600' };
export const ON_DEMAND_SERIES: ChartSeries = { label: 'On-Demand', line: 'stroke-blue-700', fill: 'fill-blue-500' };
export const RUNNING_SERIES: ChartSeries[] = [SPOT_SERIES, ON_DEMAND_SERIES];
export const LEGEND_DOT: Record<string, string> = { Spot: 'bg-green-600', 'On-Demand': 'bg-blue-500' };
